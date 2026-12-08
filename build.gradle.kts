// Top-level build file where you can add configuration options common to all of the sub-projects/modules.
/*
 * Use the Android Gradle Plugin's bundled D8/R8 rather than a separately
 * injected root buildscript dependency. AGP 8.13.2 bundles R8 8.13.19, which
 * supports Kotlin 2.3 metadata and includes the DEX verifier fixes needed by
 * the large Compose player screen. Keep the Gradle wrapper in sync at 8.13.
 */
/*
 * Phone app version. The in-app updater reads the version name as a number;
 * the "v" belongs to the release tag, not this value.
 */
extra["musikkuVersionCode"] = 143
extra["musikkuVersionName"] = "0.2.41"
extra["musikkuBetaSuffix"] = ""

/*
 * Bump this by hand before cutting each sideloaded test build ("beta2",
 * "beta3", ...) and blank it out before cutting the real release. Marks the
 * versionName above as a pre-release: AppUpdateChecker.isNewer() treats any
 * "-suffix" as older than a clean release of the same number, so testers
 * still get the update prompt once the matching tag is actually published.
 *
 * Applied to release builds as well as debug ones, and that is the whole
 * point of it. A sideloaded beta is a *release* build — signed with the real
 * key, installed over the real package — so leaving the marker off it is
 * exactly the case that strands a tester: their build calls itself 0.2.7,
 * the published 0.2.7 then matches it, isNewer() says no, and no update prompt ever
 * comes. Blanking this line is the one step that turns a beta into a release,
 * so it is the one place to get right.
 */
plugins {
    id("com.android.application") version "8.13.2" apply false
    id("com.android.library") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.3.20" apply false
    id("org.jetbrains.kotlin.multiplatform") version "2.3.20" apply false
    id("org.jetbrains.kotlin.jvm") version "2.3.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.20" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.3.20" apply false
    id("org.jetbrains.compose") version "1.10.3" apply false
}
