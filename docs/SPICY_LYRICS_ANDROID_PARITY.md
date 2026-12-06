# Spicy Lyrics upstream monitor — Android

This monitor follows the public release feed of [Spikerko/spicy-lyrics](https://github.com/Spikerko/spicy-lyrics) and prepares an Android compatibility-review pull request when a new stable upstream release appears.

## What is automatic

- GitHub Actions checks upstream releases once per hour and can also be started manually.
- A newly published stable tag updates the machine-readable upstream tracker.
- The workflow opens a draft PR containing the release link and a porting checklist.
- The tracker keeps the last observed release separate from the last release whose Android compatibility has been reviewed.

## What is deliberately not automatic

Spicy Lyrics is a Spicetify extension built for Spotify's desktop client. Its UI, Spotify hooks, Canvas access, and verification widgets cannot be copied as-is into the Android app. A new upstream release therefore does not silently replace Android lyric code.

Each draft PR must be reviewed. Compatible behavior is adapted to Kotlin/Compose and Android services, then tested before it is merged. Spotify-only behavior is marked not applicable or redesigned with an Android-native equivalent. This avoids breaking normal cover backgrounds, Canvas handling, playback, or lyric synchronization.

## Android compatibility baseline: 6.6.10

The baseline below compares the upstream 6.6.10 release with the current Android source. "Partial" means a similar foundation exists, not that the behavior is fully identical.

| Upstream area | Android baseline | Porting decision |
|---|---|---|
| Motion Artwork Background | **Android ambient blur adapted.** Fullscreen lyrics now reuse the existing 128px Canvas frame capture, blur the copy off the main thread, and crossfade it over a cover-blur fallback behind both panes. The foreground Canvas stays sharp; the existing right-edge fade blends it into the shared ambient layer. | Keep the low-resolution capture cadence and validate the visual blend/performance on physical low- and mid-range devices. The Spotify-only Motion Artwork source pipeline is not portable. |
| Calmer Spring renderer | **Partial.** Android uses Compose spring animations in its lyric renderer, but the upstream JavaScript renderer's exact feel and timing have not been matched. | Compare animation behavior, then tune Compose parameters with tests and device verification. |
| Quick Check | **Not directly portable.** The upstream challenge flow is tied to Spicy's community lyric service and Spotify extension UI. | Do not block Android lyric loading with a Spotify widget. Only add a native challenge flow if an Android lyric provider actually requires one. |
| Japanese romanization | **Partial.** Android already has an on-demand romanization path, but the 6.6.10 Japanese token grouping and reading rules are not fully matched. | Port tokenization/phrase rules with fixtures for particles, kanji compounds, and mixed Latin text. |
| Hyphenated words and contractions | **Needs parity verification.** | Verify spacing and contractions without changing provider pronunciation or timestamps. |
| Sentence capitalization | **Needs parity verification.** | Capitalize sentence starts while preserving existing Latin words and names. |
| Cyrillic х → kh | **Not confirmed.** | Add only with source-language-aware tests; never apply a global text replacement. |
| Saved lyric romanization switch | **Not confirmed.** | Check the Android Lyrics Manager / saved-lyrics path before porting. |

## Where the Android implementation lives

- shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/lyrics/LyricsTranslation.kt — on-demand translation and romanization.
- sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerLyrics.kt — lyric line rendering and animation.
- sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/NowPlayingScreen.kt — fullscreen lyrics and Canvas ambient background.
- sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/ArtworkMeshBackdrop.kt — artwork mesh generation and crossfade.

## Checklist for each upstream release PR

1. Read the upstream release notes and linked source changes.
2. Classify each item as Android-compatible, already implemented, needs adaptation, or Spotify-only.
3. Port compatible behavior into Android source sets only; do not add a dependency on the Spicetify extension.
4. Add regression tests for lyric parsing, timestamps, romanization, and animation behavior as appropriate.
5. Run :shared:jvmTest and testDevDebugUnitTest; run the Android debug and R8 release builds.
6. Test Canvas/cover fallback and lyric behavior on a physical Android device.
7. Update lastAndroidCompatibilityReviewedRelease in SPICY_LYRICS_UPSTREAM.json only after the review/port is complete.

The monitor's PR updates upstream metadata only. It is not proof that the newly released behavior has already shipped in MusikKu.
