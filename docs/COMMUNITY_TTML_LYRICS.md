# Community TTML lyrics

MusikKu supports TTML imports as both a personal local override and an
optional cross-device community contribution.

## Import and sharing

1. Open the expanded player and open **Lyrics**.
2. Open the lyrics source drawer.
3. Choose **Import & share community TTML** and select a `.ttml` file.
4. MusikKu validates the document, saves the original in app-private storage,
   and submits a copy to the Community Lyrics service as part of this explicit
   user action.

A local import is never uploaded merely because its track is played. Imports
created in earlier MusikKu versions remain private on the device unless the
listener deliberately selects **Import & share community TTML** and shares
the file. A network failure does not remove or alter the local file; retry by
performing the explicit share action again.

## Lookup order

For a track, MusikKu keeps this order:

1. The listener's own imported TTML.
2. Embedded lyrics from the local audio file.
3. The existing online lyric providers and their persistent cache.
4. A cached Community TTML document, then the shared Community Lyrics API.

Community lyrics are therefore a last-resort fallback. They do not displace a
local import or a result found by the regular providers.

## Local files and shared cache

- Only valid TTML documents containing timed lyric text are accepted.
- The maximum imported file size is 1 MiB.
- Files are copied into app-private storage; no broad storage permission is
  requested and the original document is not modified.
- The local import and remote community cache use separate directories and
  hashed filenames.
- **Remove imported TTML** removes only the listener's local override. It
  does not delete the separate shared cache or a server contribution.
- A server response is cached only when no cache already exists for the track.

## Community store behaviour

The server stores the first valid contribution for an exact track ID. An
identical retry is accepted without creating a duplicate; a different
contribution for that track is rejected rather than silently overwriting the
original. The API has no public delete or overwrite operation. This protects
existing contributions from accidental replacement, but it also means a wrong
or inappropriate submission needs operator-side moderation before the
community service is opened broadly.

The API accepts TTML documents up to 1 MiB and validates their XML structure,
timed paragraphs, UTF-8 content, and track ID. Upload and read requests are
rate-limited. Server storage is disabled unless a durable data directory is
configured.

## Deployment requirement

The Listen Together backend can also host the optional Community Lyrics API.
The service must have persistent storage mounted for its community directory.
The systemd/VM deployment uses `/var/lib/bitchord-jam/community-lyrics`.

The current Render Free blueprint intentionally leaves community storage
disabled: Render Free filesystems are ephemeral and cannot provide a persistent
disk. To enable cross-device sharing on that deployment, move the backend to a
plan that supports a persistent disk, attach it, and set
`MUSIKKU_COMMUNITY_LYRICS_DIR` under the disk's mount path. Until then,
imports stay fully local and normal lyric lookup continues working.

Spicy Lyrics' online service is not queried by MusikKu. Compatibility depends
on the imported document using TTML elements and timing metadata supported by
MusikKu's parser.
