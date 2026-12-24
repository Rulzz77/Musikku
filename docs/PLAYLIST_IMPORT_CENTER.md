# Import Center — cross-app playlist migration

MusikKu's Import Center reuses the existing YouTube Music track matcher and saves imported results as **device-owned playlists**. It does not replace the existing Spotify playlist import flow.

## Supported portable playlist files

- CSV and TSV exports, including common Spotify and Apple Music column headers.
- M3U and M3U8 playlists, including EXTINF entries.
- JSON track lists with common title, artist, album, and duration fields.
- Plain-text lists such as Artist - Title.

The portable file parser has a 4 MiB text limit and a 5,000-track limit. The Android file picker flow applies a 5 MiB file limit. Duplicate title/artist pairs are collapsed before lookup. File paths and arbitrary URLs are not fetched as media.

## Supported SQLite / ZIP library backups

The current migration reader recognizes database layouts from:

- InnerTune
- ViMusic
- Kreate (legacy and profile-based layout)
- SimpMusic
- Prism (liked songs are offered as a playlist)

The Android adapter reads the backup database in read-only mode. For ZIP files, it extracts only the first .db or .sqlite entry to a temporary app-cache file. It applies archive/database size limits and removes the temporary database after reading.

Only playlist membership and track metadata needed for matching are imported. Prism currently contributes a local Liked songs playlist because its backup schema does not expose ordinary local playlist rows in the reader. The migration does **not** restore source-app credentials, settings, downloaded audio, caches, account state, or full listening history.

## Matching and destination

Each imported source playlist is resolved with MusikKu's existing conservative Spotify-to-YouTube Music matcher. This reuses its candidate scoring and match cache rather than creating a second matcher. Tracks that cannot be safely matched are skipped and counted in the preview; they are not guessed or silently replaced.

The result is stored using OfflinePlaylists, so it remains on this device and does not require a Google/YouTube login. The source backup and the user's existing playlists are not modified.

## Known limitations

- Direct service/API imports from Apple Music, Deezer, Tidal, and Amazon Music are not added here. Their exported playlist files are supported when they use one of the portable formats above.
- SQLite backup recognition is schema-based. A future app version that changes its database layout may require a reader update.
- The first iteration imports the latest active Kreate profile only.
- Backup migration imports playable YouTube-track references only. Local files, private provider URLs, and unknown source IDs are excluded.
- A file may contain more tracks than the source catalogue currently exposes; the preview reports matched and unmatched counts.

## Verification

Run:

```powershell
.\gradlew.bat :shared:jvmTest
.\gradlew.bat testDevDebugUnitTest assembleDevDebug
.\gradlew.bat assembleProdRelease
```

On a device, verify one CSV, TSV, M3U, JSON, and text import; a backup from each supported app where available; a backup with no recognized schema; a very large file; and an import with zero matches. Confirm the resulting playlists appear under **On Device** and remain there after restarting MusikKu.
