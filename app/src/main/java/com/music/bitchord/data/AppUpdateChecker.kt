
package com.music.bitchord.data

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.music.bitchord.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

object AppUpdateChecker {

    private const val CACHE_SUBDIR = "updates"
    private const val UPDATE_PREFERENCES = "musikku_update_download"
    private const val KEY_VERSION = "version"
    private const val KEY_URL = "url"
    private const val KEY_SHA256 = "sha256"
    private const val KEY_NOTES = "notes"
    private const val KEY_SIZE_BYTES = "size_bytes"

    private const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/Rulzz77/Musikku/releases/latest"
    private const val PRODUCTION_APP_ID = "id.musikku.player"
    private const val DELTA_INDEX_ASSET = "MusikKu-delta-index.json"
    private const val MAX_DELTA_INDEX_BYTES = 64L * 1024L
    private const val MAX_RECONSTRUCTED_APK_BYTES = 512L * 1024L * 1024L
    private val DELTA_ASSET_NAME = Regex("^MusikKu-delta-[A-Za-z0-9._-]+\\.bsdiff$")

    // Use the active Android variant's version for both local installs and CI releases.
    private val APP_VERSION = BuildConfig.VERSION_NAME

    // GitHub Releases carries separate assets for production and the stable local Dev key.
    private const val PRODUCTION_APK_PREFIX = "MusikKu-"
    private const val DEVELOPMENT_APK_PREFIX = "MusikKu-dev-"
    private val APK_PREFIX = apkAssetPrefix(BuildConfig.APPLICATION_ID)

    private val json = Json {
        ignoreUnknownKeys = true
    }

    data class DeltaUpdate(
        val patchUrl: String,
        val patchSha256: String,
        val patchSizeBytes: Long,
        val fromVersion: String,
        val fromSha256: String,
        val fromSizeBytes: Long,
        val toSha256: String,
        val toSizeBytes: Long,
    )

    data class UpdateInfo(
        val version: String,
        val apkUrl: String?,
        val notes: String?,
        /** SHA-256 published by GitHub for the selected APK asset. */
        val apkSha256: String? = null,
        val apkSizeBytes: Long? = null,
        /** Optional patch from the exact installed release; full APK stays the fallback. */
        val delta: DeltaUpdate? = null,
    )

    private val _available = MutableStateFlow<UpdateInfo?>(null)
    val available = _available.asStateFlow()

    enum class DownloadStage {
        DELTA_PATCH,
        FULL_APK,
        REBUILDING,
    }

    sealed interface DownloadState {

        interface Progress : DownloadState {
            val fraction: Float
            val downloadedBytes: Long
            val totalBytes: Long?
            val stage: DownloadStage
        }

        data object Idle : DownloadState

        data class Downloading(
            /** Progress within the current stage, not the whole Delta pipeline. */
            override val fraction: Float,
            override val downloadedBytes: Long = 0L,
            override val totalBytes: Long? = null,
            override val stage: DownloadStage = DownloadStage.FULL_APK,
        ) : Progress

        data class Paused(
            override val fraction: Float,
            override val downloadedBytes: Long = 0L,
            override val totalBytes: Long? = null,
            override val stage: DownloadStage = DownloadStage.FULL_APK,
        ) : Progress

        data class Ready(
            val file: File,
        ) : DownloadState

        data class Failed(
            val message: String,
        ) : DownloadState
    }

    private val _download =
        MutableStateFlow<DownloadState>(DownloadState.Idle)

    val download = _download.asStateFlow()

    @Volatile
    private var downloadCancelled = false

    // Prevent two taps/retries from writing the same cache file concurrently.
    private val downloadMutex = Mutex()

    @Volatile
    private var activeDownloadCall: Call? = null

    /**
     * Check the latest published GitHub release.
     */
    suspend fun check() = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(LATEST_RELEASE_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "MusikKu-Android")
                .build()

            val responseBody = Http.client
                .newCall(request)
                .execute()
                .use { response ->

                    if (!response.isSuccessful) {
                        throw IllegalStateException(
                            "GitHub request failed: HTTP ${response.code}"
                        )
                    }

                    response.body.string()
                }

            val release = json.parseToJsonElement(responseBody)
                    as? JsonObject
                ?: throw IllegalStateException(
                    "Invalid GitHub release response."
                )

            val tag = release["tag_name"]
                ?.jsonPrimitive
                ?.contentOrNull
                ?: throw IllegalStateException(
                    "Release tag not found."
                )

            val latestVersion = tag.removePrefix("v")

            val notes = cleanReleaseNotes(
                release["body"]?.jsonPrimitive?.contentOrNull,
            )

            val apkAsset = selectApkAsset(
                release = release,
                supportedAbis = Build.SUPPORTED_ABIS.toList(),
                apkPrefix = APK_PREFIX,
            )

            // A delta is only an optimization. The verified full APK remains
            // available whenever the index is missing, malformed, or incompatible.
            _available.value = if (
                isNewer(latestVersion, APP_VERSION) && apkAsset != null
            ) {
                val delta = if (BuildConfig.APPLICATION_ID == PRODUCTION_APP_ID) {
                    runCatching {
                        loadDeltaAsset(
                            release = release,
                            currentVersion = APP_VERSION,
                            latestVersion = latestVersion,
                            fullApk = apkAsset,
                        )
                    }.getOrNull()
                } else {
                    null
                }
                UpdateInfo(
                    version = latestVersion,
                    apkUrl = apkAsset.url,
                    notes = notes,
                    apkSha256 = apkAsset.sha256,
                    apkSizeBytes = apkAsset.sizeBytes,
                    delta = delta,
                )
            } else {
                null
            }

        }.onFailure {
            if (it is CancellationException) throw it
            // Pertahankan state sebelumnya jika pengecekan gagal.
        }
    }

    /**
     * Finds a signed-release APK for this device and keeps GitHub's published
     * SHA-256 alongside the URL. Assets without a valid digest are deliberately
     * excluded: the updater must never mark an unverified file as installable.
     *
     * Priority:
     * 1. APK matching device ABI.
     * 2. Universal APK as fallback.
     */
    /**
     * Keeps only the actual change bullets for the in-app update notice.
     * Generated release notes commonly append contributor attribution and a
     * Full Changelog URL; those are useful on the hosting site, not in MusikKu.
     */
    internal fun cleanReleaseNotes(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val bullets = raw.lineSequence()
            .map(String::trim)
            .filter { it.startsWith("* ") || it.startsWith("- ") }
            .map { line -> line.removePrefix("* ").removePrefix("- ") }
            .map { line ->
                line.replace(
                    Regex("""\s+by\s+@[A-Za-z0-9-]+\s+in\s+https?://\S+.*$""", RegexOption.IGNORE_CASE),
                    "",
                ).replace(
                    Regex("""\[([^]]+)]\(https?://[^)]+\)"""),
                    "\$1",
                ).replace(
                    Regex("""https?://\S+"""),
                    "",
                ).replace(
                    Regex("""\s+@[A-Za-z0-9-]+\b"""),
                    "",
                ).trim()
            }
            .filter { it.isNotBlank() && !it.contains("github.com", ignoreCase = true) }
            .distinct()
            .take(12)
            .toList()
        return bullets
            .joinToString("\n") { "• $it" }
            .take(3_000)
            .takeIf(String::isNotBlank)
    }

    internal data class VerifiedApkAsset(
        val variant: String,
        val url: String,
        val sha256: String,
        val sizeBytes: Long? = null,
    )

    internal data class ParsedContentRange(
        val start: Long,
        val end: Long,
        val total: Long?,
    )

    internal fun parseContentRange(value: String?): ParsedContentRange? {
        val match = Regex("""^bytes\s+(\d+)-(\d+)/(\d+|\*)$""", RegexOption.IGNORE_CASE)
            .matchEntire(value?.trim().orEmpty()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].takeUnless { it == "*" }?.toLongOrNull()
        if (end < start || (total != null && (total <= end || total <= 0L))) return null
        return ParsedContentRange(start, end, total)
    }

    /** True only when a server confirms the exact byte offset requested by Range. */
    internal fun shouldAppendPartial(
        existingBytes: Long,
        responseCode: Int,
        contentRange: String?,
    ): Boolean = existingBytes > 0L &&
        responseCode == 206 &&
        parseContentRange(contentRange)?.start == existingBytes

    internal fun downloadProgress(currentBytes: Long, totalBytes: Long?): Float =
        if (totalBytes == null || totalBytes <= 0L) 0f
        else (currentBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)

    private fun updatePreferences(context: Context) =
        context.applicationContext.getSharedPreferences(UPDATE_PREFERENCES, Context.MODE_PRIVATE)

    private fun updateDirectory(context: Context) =
        File(context.applicationContext.filesDir, CACHE_SUBDIR)

    private fun safeVersionToken(version: String): String? =
        version.takeIf { Regex("^[A-Za-z0-9._-]{1,64}$").matches(it) }

    private fun targetApk(context: Context, version: String): File? {
        val token = safeVersionToken(version) ?: return null
        return File(updateDirectory(context), "musikku-$token.apk")
    }

    private fun partialApk(context: Context, version: String): File? =
        targetApk(context, version)?.let { File(it.parentFile, it.name + ".part") }

    private fun persistUpdateInfo(context: Context, info: UpdateInfo) {
        val saved = updatePreferences(context).edit()
            .putString(KEY_VERSION, info.version)
            .putString(KEY_URL, info.apkUrl)
            .putString(KEY_SHA256, info.apkSha256)
            .putString(KEY_NOTES, info.notes)
            .putLong(KEY_SIZE_BYTES, info.apkSizeBytes ?: 0L)
            .commit()
        check(saved) { "Tidak dapat menyimpan informasi pembaruan." }
    }

    private fun clearPersistedUpdateInfo(context: Context) {
        updatePreferences(context).edit().clear().commit()
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun isVerifiedApk(file: File, info: UpdateInfo): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        val expectedSize = info.apkSizeBytes
        if (expectedSize != null && expectedSize > 0L && file.length() != expectedSize) return false
        val expectedHash = info.apkSha256 ?: return false
        return runCatching { sha256Matches(expectedHash, sha256Of(file)) }.getOrDefault(false)
    }

    /**
     * Rehydrates the update dialog from app-private storage before MainActivity
     * observes AppUpdateChecker.available. Completed APKs stay installable
     * across process death; partial files are exposed as Paused and resumed
     * with HTTP Range on the next Download action.
     */
    suspend fun restorePersistedDownload(context: Context) = withContext(Dispatchers.IO) {
        val prefs = updatePreferences(context)
        val version = prefs.getString(KEY_VERSION, null) ?: return@withContext
        if (safeVersionToken(version) == null) {
            clearPersistedUpdateInfo(context)
            return@withContext
        }
        val target = targetApk(context, version) ?: return@withContext
        val partial = partialApk(context, version) ?: return@withContext
        val url = prefs.getString(KEY_URL, null)
        val sha256 = prefs.getString(KEY_SHA256, null)
        if (
            !isNewer(version, APP_VERSION) ||
            url.isNullOrBlank() ||
            !url.startsWith("https://github.com/", ignoreCase = true) ||
            sha256.isNullOrBlank() ||
            !isValidSha256(sha256)
        ) {
            target.delete()
            partial.delete()
            clearPersistedUpdateInfo(context)
            _available.value = null
            _download.value = DownloadState.Idle
            return@withContext
        }

        val size = prefs.getLong(KEY_SIZE_BYTES, 0L).takeIf { it > 0L }
        val info = UpdateInfo(
            version = version,
            apkUrl = url,
            notes = prefs.getString(KEY_NOTES, null),
            apkSha256 = sha256,
            apkSizeBytes = size,
        )
        if (isVerifiedApk(target, info)) {
            _download.value = DownloadState.Ready(target)
            _available.value = info
            return@withContext
        }
        if (target.exists()) target.delete()

        if (partial.isFile && partial.length() > 0L) {
            val partialLength = partial.length()
            if (size != null && partialLength > size) {
                // The saved partial is corrupt, but the release itself is still
                // available. Keep its metadata visible so the user can start
                // a clean download instead of needing another release check.
                partial.delete()
                _download.value = DownloadState.Idle
                _available.value = info
                return@withContext
            }
            // The process may have died after the final byte was written but
            // before the .part file was renamed. Verify it and recover Install.
            if (size != null && partialLength == size) {
                if (isVerifiedApk(partial, info)) {
                    // Keep the verified .part file if promotion fails. The
                    // next Download action can verify it again and retry the
                    // rename without fetching the APK a second time.
                    _download.value = if (partial.renameTo(target)) {
                        DownloadState.Ready(target)
                    } else {
                        DownloadState.Failed(
                            "APK selesai diunduh tetapi tidak dapat dipulihkan. Coba lagi.",
                        )
                    }
                    _available.value = info
                    return@withContext
                }
                partial.delete()
                _download.value = DownloadState.Failed(
                    "Verifikasi APK yang tersimpan gagal. Silakan unduh ulang.",
                )
                _available.value = info
                return@withContext
            }
            _download.value = DownloadState.Paused(
                fraction = downloadProgress(partialLength, size),
                downloadedBytes = partialLength,
                totalBytes = size,
                stage = DownloadStage.FULL_APK,
            )
        } else {
            if (partial.exists()) partial.delete()
            _download.value = DownloadState.Idle
        }
        _available.value = info
    }

    internal fun apkAssetPrefix(applicationId: String): String =
        if (applicationId == "id.musikku.dev") DEVELOPMENT_APK_PREFIX else PRODUCTION_APK_PREFIX

    internal fun selectApkAsset(
        release: JsonObject,
        supportedAbis: List<String>,
        apkPrefix: String = PRODUCTION_APK_PREFIX,
    ): VerifiedApkAsset? {
        val assets = release["assets"]
            ?.jsonArray
            ?.mapNotNull { it as? JsonObject }
            ?.mapNotNull { asset ->
                val name = asset["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val url = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val digest = asset["digest"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val uploaded = asset["state"]?.jsonPrimitive?.contentOrNull == "uploaded"

                val sha256 = digest
                    .takeIf { it.startsWith("sha256:", ignoreCase = true) }
                    ?.substringAfter(':')
                    ?.takeIf(::isValidSha256)
                    ?: return@mapNotNull null

                if (
                    !uploaded ||
                    !name.startsWith(apkPrefix, ignoreCase = true) ||
                    !name.endsWith(".apk", ignoreCase = true) ||
                    !url.startsWith("https://github.com/", ignoreCase = true)
                ) {
                    return@mapNotNull null
                }

                VerifiedApkAsset(
                    variant = name.substring(apkPrefix.length).substringBeforeLast("."),
                    url = url,
                    sha256 = sha256.lowercase(),
                    sizeBytes = asset["size"]?.jsonPrimitive?.contentOrNull
                        ?.toLongOrNull()?.takeIf { it > 0L },
                )
            }
            .orEmpty()

        return supportedAbis.firstNotNullOfOrNull { abi ->
            assets.firstOrNull { it.variant.equals(abi, ignoreCase = true) }
        } ?: assets.firstOrNull { it.variant.equals("universal", ignoreCase = true) }
    }

    /**
     * Fetches and verifies the small release index before considering a patch.
     * The index itself is pinned by GitHub's uploaded asset digest and size.
     */
    private fun loadDeltaAsset(
        release: JsonObject,
        currentVersion: String,
        latestVersion: String,
        fullApk: VerifiedApkAsset,
    ): DeltaUpdate? {
        val indexAsset = release["assets"]
            ?.jsonArray
            ?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { asset ->
                asset["name"]?.jsonPrimitive?.contentOrNull == DELTA_INDEX_ASSET &&
                    asset["state"]?.jsonPrimitive?.contentOrNull == "uploaded"
            } ?: return null

        val url = indexAsset["browser_download_url"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.startsWith("https://github.com/", ignoreCase = true) }
            ?: return null
        val sha256 = indexAsset["digest"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.startsWith("sha256:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.takeIf(::isValidSha256)
            ?: return null
        val size = indexAsset["size"]?.jsonPrimitive?.contentOrNull
            ?.toLongOrNull()
            ?.takeIf { it in 1L..MAX_DELTA_INDEX_BYTES }
            ?: return null

        val bytes = Http.client.newCall(
            Request.Builder()
                .url(url)
                .header("User-Agent", "MusikKu-Android")
                .build(),
        ).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body ?: return null
            if (body.contentLength() > MAX_DELTA_INDEX_BYTES) return null
            body.byteStream().use { input ->
                val output = ByteArrayOutputStream(size.toInt())
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size().toLong() + count > MAX_DELTA_INDEX_BYTES) return null
                    output.write(buffer, 0, count)
                }
                output.toByteArray().takeIf { it.size.toLong() == size } ?: return null
            }
        }
        val actualHash = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
        if (!sha256Matches(sha256, actualHash)) return null

        val index = runCatching {
            json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
        }.getOrNull() ?: return null

        return selectDeltaAsset(
            release = release,
            index = index,
            currentVersion = currentVersion,
            latestVersion = latestVersion,
            fullApk = fullApk,
            applicationId = BuildConfig.APPLICATION_ID,
        )
    }

    /**
     * Only accepts a patch whose source version/hash/size exactly match the
     * installed APK and whose target matches the already-verified full APK.
     */
    internal fun selectDeltaAsset(
        release: JsonObject,
        index: JsonObject,
        currentVersion: String,
        latestVersion: String,
        fullApk: VerifiedApkAsset,
        applicationId: String,
    ): DeltaUpdate? {
        if (
            applicationId != PRODUCTION_APP_ID ||
            index["schemaVersion"]?.jsonPrimitive?.contentOrNull != "1" ||
            index["applicationId"]?.jsonPrimitive?.contentOrNull != PRODUCTION_APP_ID ||
            index["toVersion"]?.jsonPrimitive?.contentOrNull != latestVersion
        ) {
            return null
        }
        val fullSize = fullApk.sizeBytes?.takeIf { it in 1L..MAX_RECONSTRUCTED_APK_BYTES } ?: return null
        val patchEntry = index["patches"]
            ?.jsonArray
            ?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { entry ->
                entry["fromVersion"]?.jsonPrimitive?.contentOrNull == currentVersion &&
                    entry["variant"]?.jsonPrimitive?.contentOrNull
                        ?.equals(fullApk.variant, ignoreCase = true) == true
            } ?: return null

        val fromSha256 = patchEntry["fromSha256"]?.jsonPrimitive?.contentOrNull
            ?.takeIf(::isValidSha256)
            ?: return null
        val fromSizeBytes = patchEntry["fromSizeBytes"]?.jsonPrimitive?.contentOrNull
            ?.toLongOrNull()
            ?.takeIf { it in 1L..MAX_RECONSTRUCTED_APK_BYTES }
            ?: return null
        val toSha256 = patchEntry["toSha256"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { sha256Matches(fullApk.sha256, it) }
            ?: return null
        val toSizeBytes = patchEntry["toSizeBytes"]?.jsonPrimitive?.contentOrNull
            ?.toLongOrNull()
            ?.takeIf { it == fullSize }
            ?: return null
        val assetName = patchEntry["assetName"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { DELTA_ASSET_NAME.matches(it) }
            ?: return null

        val patchAsset = release["assets"]
            ?.jsonArray
            ?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull == assetName }
            ?: return null
        if (patchAsset["state"]?.jsonPrimitive?.contentOrNull != "uploaded") return null
        val patchUrl = patchAsset["browser_download_url"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.startsWith("https://github.com/", ignoreCase = true) }
            ?: return null
        val patchSha256 = patchAsset["digest"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.startsWith("sha256:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.takeIf(::isValidSha256)
            ?: return null
        val patchSizeBytes = patchAsset["size"]?.jsonPrimitive?.contentOrNull
            ?.toLongOrNull()
            ?.takeIf { it in 1L until (fullSize - fullSize / 10L) }
            ?: return null

        return DeltaUpdate(
            patchUrl = patchUrl,
            patchSha256 = patchSha256,
            patchSizeBytes = patchSizeBytes,
            fromVersion = currentVersion,
            fromSha256 = fromSha256,
            fromSizeBytes = fromSizeBytes,
            toSha256 = toSha256,
            toSizeBytes = toSizeBytes,
        )
    }

    internal fun isValidSha256(value: String): Boolean =
        value.length == 64 && value.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }

    internal fun sha256Matches(expected: String, actual: String): Boolean =
        isValidSha256(expected) &&
            isValidSha256(actual) &&
            MessageDigest.isEqual(
                expected.lowercase().toByteArray(Charsets.US_ASCII),
                actual.lowercase().toByteArray(Charsets.US_ASCII),
            )

    /**
     * Clear old updater files from both the former cache location and the
     * durable app-private update directory.
     */
    suspend fun clearCache(context: Context) = withContext(Dispatchers.IO) {
        listOf(
            File(context.cacheDir, CACHE_SUBDIR),
            updateDirectory(context),
        ).forEach { directory ->
            directory.listFiles()?.forEach { file ->
                if (file.isDirectory) file.deleteRecursively() else file.delete()
            }
        }
        clearPersistedUpdateInfo(context)
        _download.value = DownloadState.Idle
    }

    /**
     * Downloads a small BSDIFF patch, verifies it, then reconstructs a complete
     * APK from the exact installed base APK. Android's package installer still
     * receives a normal, full APK after the reconstructed bytes match GitHub.
     */
    private fun downloadAndRebuildDelta(
        context: Context,
        info: UpdateInfo,
        delta: DeltaUpdate,
        target: File,
    ) {
        if (
            delta.fromVersion != APP_VERSION ||
            delta.toSha256 != info.apkSha256 ||
            delta.toSizeBytes != info.apkSizeBytes ||
            !isValidSha256(delta.fromSha256) ||
            !isValidSha256(delta.patchSha256) ||
            !delta.patchUrl.startsWith("https://github.com/", ignoreCase = true)
        ) {
            throw IOException("Informasi delta tidak cocok dengan pembaruan ini.")
        }

        val installedApk = File(context.applicationInfo.sourceDir)
        if (
            !installedApk.isFile ||
            installedApk.length() != delta.fromSizeBytes ||
            !sha256Matches(delta.fromSha256, sha256Of(installedApk))
        ) {
            throw IOException("APK terpasang bukan versi dasar yang cocok untuk delta.")
        }

        val directory = updateDirectory(context)
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Tidak dapat membuat folder sementara pembaruan.")
        }
        val patchFile = File(directory, "musikku-${info.version}.delta.part")
        val rebuiltFile = File(directory, "musikku-${info.version}.rebuilt.part")
        patchFile.delete()
        rebuiltFile.delete()

        val call = Http.client.newCall(
            Request.Builder()
                .url(delta.patchUrl)
                .header("User-Agent", "MusikKu-Android")
                .build(),
        )
        activeDownloadCall = call
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            call.execute().use { response ->
                if (response.code != 200) {
                    throw IOException("Unduhan delta gagal: HTTP ${response.code}.")
                }
                val body = response.body ?: throw IOException("Respons delta kosong.")
                if (body.contentLength() > delta.patchSizeBytes) {
                    throw IOException("Ukuran delta melebihi batas yang diumumkan.")
                }
                body.byteStream().use { input ->
                    FileOutputStream(patchFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var bytesSinceSync = 0L
                        while (true) {
                            if (downloadCancelled) {
                                throw IOException("Unduhan delta dijeda.")
                            }
                            val count = input.read(buffer)
                            if (count < 0) break
                            downloaded += count
                            if (downloaded > delta.patchSizeBytes) {
                                throw IOException("Ukuran delta tidak sesuai.")
                            }
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                            bytesSinceSync += count
                            if (bytesSinceSync >= 1024L * 1024L) {
                                output.fd.sync()
                                bytesSinceSync = 0L
                            }
                            _download.value = DownloadState.Downloading(
                                fraction = downloadProgress(downloaded, delta.patchSizeBytes),
                                downloadedBytes = downloaded,
                                totalBytes = delta.patchSizeBytes,
                                stage = DownloadStage.DELTA_PATCH,
                            )
                        }
                        output.flush()
                        output.fd.sync()
                    }
                }
            }
            if (downloadCancelled) throw IOException("Unduhan delta dijeda.")
            if (downloaded != delta.patchSizeBytes) {
                throw IOException("Unduhan delta belum lengkap.")
            }
            val actualPatchHash = digest.digest().joinToString("") { "%02x".format(it) }
            if (!sha256Matches(delta.patchSha256, actualPatchHash)) {
                throw IOException("Verifikasi integritas delta gagal.")
            }

            BsdiffPatchApplier.apply(
                oldFile = installedApk,
                patchFile = patchFile,
                outputFile = rebuiltFile,
                expectedOutputBytes = delta.toSizeBytes,
            ) { written, total ->
                if (downloadCancelled) throw IOException("Rekonstruksi delta dijeda.")
                _download.value = DownloadState.Downloading(
                    fraction = downloadProgress(written, total),
                    downloadedBytes = written,
                    totalBytes = total,
                    stage = DownloadStage.REBUILDING,
                )
            }

            if (!isVerifiedApk(rebuiltFile, info)) {
                throw IOException("Verifikasi APK hasil rekonstruksi gagal.")
            }
            if (target.exists() && !target.delete()) {
                throw IOException("Tidak dapat mengganti APK hasil pembaruan.")
            }
            if (!rebuiltFile.renameTo(target)) {
                throw IOException("APK hasil rekonstruksi tidak dapat disiapkan untuk pemasangan.")
            }
        } catch (error: Exception) {
            rebuiltFile.delete()
            throw error
        } finally {
            patchFile.delete()
            if (activeDownloadCall === call) activeDownloadCall = null
        }
    }

    /**
     * A Delta patch is temporary and is deleted when that attempt is paused.
     * Report it as 0 bytes on resume; a full-APK partial remains resumable.
     */
    private fun pausedDownloadState(partialApk: File?): DownloadState.Paused {
        val current = _download.value as? DownloadState.Downloading
        if (
            current?.stage == DownloadStage.DELTA_PATCH ||
            current?.stage == DownloadStage.REBUILDING
        ) {
            return DownloadState.Paused(
                fraction = 0f,
                downloadedBytes = 0L,
                totalBytes = _available.value?.delta?.patchSizeBytes,
                stage = DownloadStage.DELTA_PATCH,
            )
        }

        val savedBytes = partialApk?.takeIf { it.isFile }?.length() ?: 0L
        val totalBytes = _available.value?.apkSizeBytes
        return DownloadState.Paused(
            fraction = downloadProgress(savedBytes, totalBytes),
            downloadedBytes = savedBytes,
            totalBytes = totalBytes,
            stage = DownloadStage.FULL_APK,
        )
    }

    /**
     * Downloads the verified release APK. Existing .part bytes are hashed and
     * resumed with HTTP Range; a 200 response safely restarts from byte zero,
     * while a matching 206 response appends only at the requested offset.
     */
    suspend fun downloadApk(context: Context) = withContext(Dispatchers.IO) {
        if (!downloadMutex.tryLock()) return@withContext

        var activeCall: Call? = null
        var temporary: File? = null
        downloadCancelled = false
        try {
            val info = _available.value ?: return@withContext
            val url = info.apkUrl
            val expectedSha256 = info.apkSha256
            if (url.isNullOrBlank() || expectedSha256.isNullOrBlank()) {
                _download.value = DownloadState.Failed(
                    "APK atau informasi integritasnya tidak tersedia.",
                )
                return@withContext
            }
            if (!url.startsWith("https://github.com/", ignoreCase = true) || !isValidSha256(expectedSha256)) {
                _download.value = DownloadState.Failed(
                    "Informasi unduhan APK tidak valid. Instalasi otomatis dibatalkan.",
                )
                return@withContext
            }

            val directory = updateDirectory(context)
            if (!directory.exists() && !directory.mkdirs()) {
                _download.value = DownloadState.Failed("Tidak dapat membuat folder pembaruan.")
                return@withContext
            }
            val target = targetApk(context, info.version)
                ?: throw IllegalArgumentException("Versi pembaruan tidak valid.")
            val part = partialApk(context, info.version)
                ?: throw IllegalArgumentException("Nama file pembaruan tidak valid.")
            temporary = part

            // Persist the exact URL, version and digest before the first byte is
            // requested, so a killed process can identify and safely resume it.
            persistUpdateInfo(context, info)

            directory.listFiles()?.forEach { file ->
                if (file != target && file != part && !file.deleteRecursively()) {
                    throw IOException("Tidak dapat membersihkan file pembaruan lama.")
                }
            }

            if (isVerifiedApk(target, info)) {
                _download.value = DownloadState.Ready(target)
                return@withContext
            }
            if (target.exists()) target.delete()

            info.delta?.let { delta ->
                try {
                    _download.value = DownloadState.Downloading(
                        fraction = 0f,
                        downloadedBytes = 0L,
                        totalBytes = delta.patchSizeBytes,
                        stage = DownloadStage.DELTA_PATCH,
                    )
                    downloadAndRebuildDelta(context, info, delta, target)
                    _download.value = DownloadState.Ready(target)
                    return@withContext
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (deltaError: Exception) {
                    target.delete()
                    if (downloadCancelled) throw deltaError
                    // Patch is optional. Keep the original full-APK flow as a safe fallback.
                    _download.value = DownloadState.Downloading(
                        fraction = 0f,
                        downloadedBytes = 0L,
                        totalBytes = info.apkSizeBytes,
                        stage = DownloadStage.FULL_APK,
                    )
                }
            }

            var existingBytes = if (part.isFile) part.length() else 0L
            val expectedSize = info.apkSizeBytes
            if (expectedSize != null && existingBytes > expectedSize) {
                part.delete()
                existingBytes = 0L
            }
            if (expectedSize != null && existingBytes == expectedSize && existingBytes > 0L) {
                if (isVerifiedApk(part, info)) {
                    check(part.renameTo(target)) { "APK terverifikasi tetapi tidak dapat disiapkan untuk pemasangan." }
                    _download.value = DownloadState.Ready(target)
                    return@withContext
                }
                part.delete()
                existingBytes = 0L
            }

            _download.value = DownloadState.Downloading(
                fraction = downloadProgress(existingBytes, expectedSize),
                downloadedBytes = existingBytes,
                totalBytes = expectedSize,
                stage = DownloadStage.FULL_APK,
            )

            val digest = MessageDigest.getInstance("SHA-256")
            if (existingBytes > 0L) {
                part.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
            }

            fun createCall(offset: Long): Call {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "MusikKu-Android")
                    .apply {
                        if (offset > 0L) header("Range", "bytes=$offset-")
                    }
                    .build()
                return Http.client.newCall(request)
            }

            activeCall = createCall(existingBytes)
            activeDownloadCall = activeCall
            if (downloadCancelled) {
                _download.value = DownloadState.Paused(
                    fraction = downloadProgress(existingBytes, expectedSize),
                    downloadedBytes = existingBytes,
                    totalBytes = expectedSize,
                    stage = DownloadStage.FULL_APK,
                )
                return@withContext
            }

            var response = activeCall!!.execute()
            // A stale or non-range-aware intermediary may answer 416. Discard
            // the unusable partial once and safely retry the same asset from zero.
            if (response.code == 416 && existingBytes > 0L) {
                response.close()
                part.delete()
                existingBytes = 0L
                digest.reset()
                activeCall = createCall(0L)
                activeDownloadCall = activeCall
                if (downloadCancelled) {
                    _download.value = DownloadState.Paused(
                        fraction = 0f,
                        downloadedBytes = 0L,
                        totalBytes = expectedSize,
                        stage = DownloadStage.FULL_APK,
                    )
                    return@withContext
                }
                response = activeCall!!.execute()
            }

            response.use { received ->
                if (received.code != 200 && received.code != 206) {
                    throw IOException("Download gagal: HTTP ${received.code}")
                }

                val contentRangeHeader = received.header("Content-Range")
                val parsedRange = parseContentRange(contentRangeHeader)
                if (received.code == 206 && parsedRange?.start != existingBytes) {
                    throw IOException("Server mengirim bagian APK yang tidak sesuai. Coba lanjutkan lagi.")
                }

                val append = shouldAppendPartial(existingBytes, received.code, contentRangeHeader)
                if (received.code == 200 && existingBytes > 0L) {
                    // Server ignored Range: never append a full response to a
                    // partial file, which would create an invalid APK.
                    part.delete()
                    digest.reset()
                    existingBytes = 0L
                }

                val body = received.body ?: throw IOException("Respons unduhan kosong.")
                val totalBytes = parsedRange?.total
                    ?: expectedSize
                    ?: body.contentLength().takeIf { it >= 0L }?.let { existingBytes + it }
                var downloadedBytes = existingBytes
                var bytesSinceSync = 0L

                body.byteStream().use { input ->
                    FileOutputStream(part, append).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            if (downloadCancelled) {
                                output.fd.sync()
                                _download.value = DownloadState.Paused(
                                    fraction = downloadProgress(downloadedBytes, totalBytes),
                                    downloadedBytes = downloadedBytes,
                                    totalBytes = totalBytes,
                                    stage = DownloadStage.FULL_APK,
                                )
                                return@withContext
                            }

                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                            downloadedBytes += count
                            bytesSinceSync += count

                            // Keep the partial durable during long downloads, not
                            // merely when the output stream eventually closes.
                            if (bytesSinceSync >= 1024L * 1024L) {
                                output.fd.sync()
                                bytesSinceSync = 0L
                            }
                            _download.value = DownloadState.Downloading(
                                fraction = downloadProgress(downloadedBytes, totalBytes),
                                downloadedBytes = downloadedBytes,
                                totalBytes = totalBytes,
                                stage = DownloadStage.FULL_APK,
                            )
                        }
                        output.flush()
                        output.fd.sync()
                    }
                }
            }

            if (downloadCancelled) {
                _download.value = DownloadState.Paused(
                    fraction = downloadProgress(part.length(), expectedSize),
                    downloadedBytes = part.length(),
                    totalBytes = expectedSize,
                    stage = DownloadStage.FULL_APK,
                )
                return@withContext
            }

            check(part.isFile && part.length() > 0L) {
                "File APK kosong atau tidak ditemukan."
            }
            if (expectedSize != null && part.length() != expectedSize) {
                throw IOException("Unduhan belum lengkap. Tekan lanjutkan untuk meneruskan dari bagian terakhir.")
            }

            val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
            if (!sha256Matches(expectedSha256, actualSha256)) {
                part.delete()
                throw IllegalStateException(
                    "Verifikasi integritas APK gagal. Unduhan yang rusak telah dihapus.",
                )
            }

            if (target.exists() && !target.delete()) {
                throw IOException("Tidak dapat mengganti APK pembaruan lama.")
            }
            check(part.renameTo(target)) {
                "APK sudah diverifikasi, tetapi tidak dapat disiapkan untuk pemasang."
            }
            _download.value = DownloadState.Ready(target)
        } catch (cancelled: CancellationException) {
            _download.value = pausedDownloadState(temporary)
            throw cancelled
        } catch (error: Exception) {
            _download.value = if (downloadCancelled) {
                pausedDownloadState(temporary)
            } else {
                DownloadState.Failed(error.message ?: "Download gagal.")
            }
        } finally {
            if (activeCall != null && activeDownloadCall === activeCall) {
                activeDownloadCall = null
            }
            downloadMutex.unlock()
        }
    }

    /** Request a pause. The partial APK and its metadata are deliberately kept. */
    fun cancelDownload() {
        downloadCancelled = true
        activeDownloadCall?.cancel()
    }

    /** Leave the last durable bytes available for the next attempt. */
    fun resetDownload() {
        cancelDownload()
        _download.value = when (val current = _download.value) {
            is DownloadState.Downloading -> {
                if (current.stage == DownloadStage.FULL_APK) {
                    DownloadState.Paused(
                        fraction = current.fraction,
                        downloadedBytes = current.downloadedBytes,
                        totalBytes = current.totalBytes,
                        stage = current.stage,
                    )
                } else {
                    DownloadState.Paused(
                        fraction = 0f,
                        downloadedBytes = 0L,
                        totalBytes = _available.value?.delta?.patchSizeBytes,
                        stage = DownloadStage.DELTA_PATCH,
                    )
                }
            }
            is DownloadState.Paused -> current
            else -> DownloadState.Paused(
                fraction = 0f,
                downloadedBytes = 0L,
                totalBytes = _available.value?.apkSizeBytes,
                stage = DownloadStage.FULL_APK,
            )
        }
    }

    /** Open Android package installer after the completed APK has been verified. */
    fun installApk(
        context: Context,
        file: File,
    ) {
        val info = _available.value
        val readyFile = (_download.value as? DownloadState.Ready)?.file
        val expectedFile = info?.let { targetApk(context, it.version) }
        val expectedSize = info?.apkSizeBytes
        if (
            !file.isFile ||
            file.length() <= 0L ||
            info == null ||
            readyFile == null ||
            runCatching { readyFile.canonicalFile != file.canonicalFile }.getOrDefault(true) ||
            expectedFile == null ||
            runCatching { file.canonicalFile != expectedFile.canonicalFile }.getOrDefault(true) ||
            (expectedSize != null && file.length() != expectedSize)
        ) {
            _download.value = DownloadState.Failed("File APK tidak valid atau tidak cocok dengan pembaruan ini.")
            return
        }

        if (!context.packageManager.canRequestPackageInstalls()) {
            val opened = runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                        .setData("package:${context.packageName}".toUri())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.isSuccess
            if (opened) return
        }

        runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK,
                )
            context.startActivity(intent)
        }.onFailure { error ->
            _download.value = DownloadState.Failed(
                error.message ?: "Tidak dapat membuka installer.",
            )
        }
    }

    private data class ParsedVersion(
        val parts: List<Int>,
        val isPreRelease: Boolean,
    )

    /**
     * Parse version, for example:
     * 1.0.0
     * 1.0.1
     * 1.0.0-beta
     */
    private fun parseVersion(raw: String): ParsedVersion {

        val dashIndex = raw.indexOf('-')

        val base = if (dashIndex >= 0) {
            raw.substring(0, dashIndex)
        } else {
            raw
        }

        return ParsedVersion(
            parts = base.split(".").map { part ->
                part.toIntOrNull() ?: 0
            },
            isPreRelease = dashIndex >= 0,
        )
    }

    /**
     * Compare numeric versions.
     *
     * 1.10.0 > 1.9.0
     * 1.0.1 > 1.0.0
     * 1.0.0 > 1.0.0-beta
     */
    private fun isNewer(
        latest: String,
        current: String,
    ): Boolean {

        val latestVersion = parseVersion(latest)
        val currentVersion = parseVersion(current)

        val maxParts = maxOf(
            latestVersion.parts.size,
            currentVersion.parts.size,
        )

        for (index in 0 until maxParts) {

            val latestPart =
                latestVersion.parts.getOrElse(index) { 0 }

            val currentPart =
                currentVersion.parts.getOrElse(index) { 0 }

            if (latestPart != currentPart) {
                return latestPart > currentPart
            }
        }

        return currentVersion.isPreRelease &&
                !latestVersion.isPreRelease
    }
}
