package com.music.bitchord.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckerTest {

    @Test
    fun `selects the APK matching the first supported device ABI`() {
        val arm64Hash = "a".repeat(64)
        val universalHash = "b".repeat(64)
        val release = releaseJson(
            asset("MusikKu-universal.apk", universalHash),
            asset("MusikKu-armeabi-v7a.apk", "c".repeat(64)),
            asset("MusikKu-arm64-v8a.apk", arm64Hash),
        )

        val selected = AppUpdateChecker.selectApkAsset(
            release = release,
            supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
        )

        assertNotNull(selected)
        assertEquals("arm64-v8a", selected?.variant)
        assertEquals(arm64Hash, selected?.sha256)
        assertEquals(12_345L, selected?.sizeBytes)
        assertTrue(selected?.url?.endsWith("MusikKu-arm64-v8a.apk") == true)
    }

    @Test
    fun `falls back to a verified universal APK when no ABI matches`() {
        val universalHash = "d".repeat(64)
        val release = releaseJson(
            asset("MusikKu-universal.apk", universalHash),
            asset("MusikKu-x86_64.apk", "e".repeat(64)),
        )

        val selected = AppUpdateChecker.selectApkAsset(
            release = release,
            supportedAbis = listOf("riscv64"),
        )

        assertEquals("universal", selected?.variant)
        assertEquals(universalHash, selected?.sha256)
    }

    @Test
    fun `selects APK assets for the installed app variant only`() {
        val productionHash = "1".repeat(64)
        val developmentHash = "2".repeat(64)
        val release = releaseJson(
            asset("MusikKu-arm64-v8a.apk", productionHash),
            asset("MusikKu-dev-arm64-v8a.apk", developmentHash),
        )

        val production = AppUpdateChecker.selectApkAsset(
            release = release,
            supportedAbis = listOf("arm64-v8a"),
            apkPrefix = AppUpdateChecker.apkAssetPrefix("id.musikku.player"),
        )
        val development = AppUpdateChecker.selectApkAsset(
            release = release,
            supportedAbis = listOf("arm64-v8a"),
            apkPrefix = AppUpdateChecker.apkAssetPrefix("id.musikku.dev"),
        )

        assertEquals("arm64-v8a", production?.variant)
        assertEquals(productionHash, production?.sha256)
        assertTrue(production?.url?.endsWith("MusikKu-arm64-v8a.apk") == true)

        assertEquals("arm64-v8a", development?.variant)
        assertEquals(developmentHash, development?.sha256)
        assertTrue(development?.url?.endsWith("MusikKu-dev-arm64-v8a.apk") == true)
    }

    @Test
    fun `uses separate release asset prefixes for Dev and production packages`() {
        assertEquals("MusikKu-", AppUpdateChecker.apkAssetPrefix("id.musikku.player"))
        assertEquals("MusikKu-dev-", AppUpdateChecker.apkAssetPrefix("id.musikku.dev"))
    }

    @Test
    fun `ignores assets without a valid uploaded SHA-256 digest`() {
        val release = releaseJson(
            asset("MusikKu-arm64-v8a.apk", digest = null),
            asset("MusikKu-armeabi-v7a.apk", "not-a-hash"),
            asset("MusikKu-universal.apk", "f".repeat(64), state = "new"),
        )

        val selected = AppUpdateChecker.selectApkAsset(
            release = release,
            supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
        )

        assertNull(selected)
    }

    @Test
    fun `only accepts HTTPS GitHub release asset URLs`() {
        val release = releaseJson(
            asset(
                name = "MusikKu-arm64-v8a.apk",
                digest = "1".repeat(64),
                url = "http://example.invalid/MusikKu-arm64-v8a.apk",
            ),
        )

        val selected = AppUpdateChecker.selectApkAsset(
            release = release,
            supportedAbis = listOf("arm64-v8a"),
        )

        assertNull(selected)
    }

    @Test
    fun `release notes keep change bullets and remove GitHub references`() {
        val notes = AppUpdateChecker.cleanReleaseNotes(
            """
            ## What's Changed
            * Add saved songs to Library by @Rulzz77 in https://github.com/Rulzz77/Musikku/pull/162
            * Improve the update dialog [implementation details](https://github.com/Rulzz77/Musikku/compare/a...b)

            **Full Changelog**: https://github.com/Rulzz77/Musikku/compare/a...b
            """.trimIndent(),
        )

        assertEquals(
            "• Add saved songs to Library\n• Improve the update dialog implementation details",
            notes,
        )
        assertFalse(notes.orEmpty().contains("github.com", ignoreCase = true))
        assertFalse(notes.orEmpty().contains("Rulzz77", ignoreCase = true))
    }

    @Test
    fun `release notes without change bullets are omitted`() {
        assertNull(AppUpdateChecker.cleanReleaseNotes("## Full Changelog\nhttps://github.com/compare/a...b"))
        assertNull(AppUpdateChecker.cleanReleaseNotes(null))
    }

    @Test
    fun `checksum comparison accepts case differences but rejects mismatch`() {
        val expected = "abcdef0123456789".repeat(4)
        assertTrue(AppUpdateChecker.sha256Matches(expected, expected.uppercase()))
        assertFalse(AppUpdateChecker.sha256Matches(expected, "0".repeat(64)))
        assertFalse(AppUpdateChecker.sha256Matches("short", expected))
    }

    @Test
    fun `parses a valid HTTP content range for resumed downloads`() {
        val range = AppUpdateChecker.parseContentRange("bytes 5242880-9999999/10000000")

        assertNotNull(range)
        assertEquals(5_242_880L, range?.start)
        assertEquals(9_999_999L, range?.end)
        assertEquals(10_000_000L, range?.total)
    }

    @Test
    fun `rejects malformed or impossible HTTP content ranges`() {
        assertNull(AppUpdateChecker.parseContentRange(null))
        assertNull(AppUpdateChecker.parseContentRange("bytes 10-9/100"))
        assertNull(AppUpdateChecker.parseContentRange("bytes 10-100/100"))
        assertNull(AppUpdateChecker.parseContentRange("items 10-20/100"))
    }

    @Test
    fun `appends only when server confirms the exact requested byte offset`() {
        assertTrue(
            AppUpdateChecker.shouldAppendPartial(
                existingBytes = 5_242_880L,
                responseCode = 206,
                contentRange = "bytes 5242880-9999999/10000000",
            ),
        )
        assertFalse(
            AppUpdateChecker.shouldAppendPartial(
                existingBytes = 5_242_880L,
                responseCode = 206,
                contentRange = "bytes 0-9999999/10000000",
            ),
        )
        assertFalse(
            AppUpdateChecker.shouldAppendPartial(
                existingBytes = 5_242_880L,
                responseCode = 200,
                contentRange = null,
            ),
        )
        assertFalse(
            AppUpdateChecker.shouldAppendPartial(
                existingBytes = 0L,
                responseCode = 206,
                contentRange = "bytes 0-9999999/10000000",
            ),
        )
    }

    @Test
    fun `download progress is derived from durable bytes and bounded`() {
        assertEquals(0.5f, AppUpdateChecker.downloadProgress(50L, 100L), 0.0001f)
        assertEquals(1f, AppUpdateChecker.downloadProgress(150L, 100L), 0.0001f)
        assertEquals(0f, AppUpdateChecker.downloadProgress(50L, null), 0.0001f)
        assertEquals(0f, AppUpdateChecker.downloadProgress(50L, 0L), 0.0001f)
    }

    @Test
    fun `selects a delta only for the exact production base and verified target APK`() {
        val oldHash = "a".repeat(64)
        val targetHash = "b".repeat(64)
        val patchHash = "c".repeat(64)
        val assetName = "MusikKu-delta-arm64-v8a-from-1.1.2.bsdiff"
        val release = releaseJson(
            asset("MusikKu-arm64-v8a.apk", targetHash, size = 1_000_000L),
            asset(assetName, patchHash, size = 80_000L),
        )
        val index = Json.parseToJsonElement(
            """
            {
              "schemaVersion": 1,
              "applicationId": "id.musikku.player",
              "toVersion": "1.1.3",
              "patches": [{
                "fromVersion": "1.1.2",
                "variant": "arm64-v8a",
                "assetName": "$assetName",
                "fromSha256": "$oldHash",
                "fromSizeBytes": 900000,
                "toSha256": "$targetHash",
                "toSizeBytes": 1000000
              }]
            }
            """.trimIndent(),
        ).jsonObject

        val selected = AppUpdateChecker.selectDeltaAsset(
            release = release,
            index = index,
            currentVersion = "1.1.2",
            latestVersion = "1.1.3",
            fullApk = AppUpdateChecker.VerifiedApkAsset(
                variant = "arm64-v8a",
                url = "https://github.com/Rulzz77/Musikku/releases/download/v1.1.3/MusikKu-arm64-v8a.apk",
                sha256 = targetHash,
                sizeBytes = 1_000_000L,
            ),
            applicationId = "id.musikku.player",
        )

        assertNotNull(selected)
        assertEquals("1.1.2", selected?.fromVersion)
        assertEquals(oldHash, selected?.fromSha256)
        assertEquals(targetHash, selected?.toSha256)
        assertEquals(80_000L, selected?.patchSizeBytes)
    }

    @Test
    fun `rejects delta for another base version another app or a large patch`() {
        val oldHash = "a".repeat(64)
        val targetHash = "b".repeat(64)
        val patchHash = "c".repeat(64)
        val assetName = "MusikKu-delta-arm64-v8a-from-1.1.2.bsdiff"
        val release = releaseJson(
            asset("MusikKu-arm64-v8a.apk", targetHash, size = 1_000_000L),
            asset(assetName, patchHash, size = 950_000L),
        )
        val index = Json.parseToJsonElement(
            """
            {
              "schemaVersion": 1,
              "applicationId": "id.musikku.player",
              "toVersion": "1.1.3",
              "patches": [{
                "fromVersion": "1.1.2",
                "variant": "arm64-v8a",
                "assetName": "$assetName",
                "fromSha256": "$oldHash",
                "fromSizeBytes": 900000,
                "toSha256": "$targetHash",
                "toSizeBytes": 1000000
              }]
            }
            """.trimIndent(),
        ).jsonObject
        val fullApk = AppUpdateChecker.VerifiedApkAsset(
            variant = "arm64-v8a",
            url = "https://github.com/Rulzz77/Musikku/releases/download/v1.1.3/MusikKu-arm64-v8a.apk",
            sha256 = targetHash,
            sizeBytes = 1_000_000L,
        )

        assertNull(
            AppUpdateChecker.selectDeltaAsset(
                release, index, "1.1.1", "1.1.3", fullApk, "id.musikku.player",
            ),
        )
        assertNull(
            AppUpdateChecker.selectDeltaAsset(
                release, index, "1.1.2", "1.1.3", fullApk, "id.musikku.dev",
            ),
        )
        assertNull(
            AppUpdateChecker.selectDeltaAsset(
                release, index, "1.1.2", "1.1.3", fullApk, "id.musikku.player",
            ),
        )
    }

    private fun releaseJson(vararg assets: String) =
        Json.parseToJsonElement(
            """{"assets":[${assets.joinToString(",")}]}""",
        ).jsonObject

    private fun asset(
        name: String,
        digest: String?,
        state: String = "uploaded",
        url: String = "https://github.com/Rulzz77/Musikku/releases/download/v0.1.93/$name",
        size: Long = 12_345L,
    ): String {
        val digestJson = digest?.let { """"digest":"sha256:$it",""" } ?: ""
        return """{"name":"$name","browser_download_url":"$url","size":$size,$digestJson"state":"$state"}"""
    }
}
