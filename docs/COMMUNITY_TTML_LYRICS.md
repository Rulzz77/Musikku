# Community TTML lyrics

MusikKu supports private local TTML imports and cross-device community
contributions. A community submission is **not published automatically**:
it enters a review queue first, and only an operator-approved version is served
to other listeners.

## Import and submit

1. Open the expanded player and open **Lyrics**.
2. Open the lyrics source drawer.
3. Choose **Import & submit community TTML** and select a timed `.ttml` file.
4. MusikKu validates the file, saves it in app-private storage, then submits a
   copy for community review.

The local copy takes effect immediately for the importing listener and remains
available offline. Network failure never removes that local copy. Older local
imports are not uploaded automatically; the listener must explicitly submit
them from the import action.

## What other listeners receive

The backend keeps one approved public version per exact track ID. New uploads
and corrections go into a pending queue. An operator reviews each candidate
and either approves or rejects it.

- Approving a first contribution publishes it for the matching track.
- Approving a correction replaces the current public version.
- The previous published version is preserved in a bounded history (up to ten
  versions per track).
- A rejected submission never changes the version currently served.
- Identical submissions are idempotent and do not create duplicate queue items.
- Public lookup only returns approved documents.

Android checks a saved community copy first. It refreshes that copy from the
server every five minutes on the next community lookup. If the device is
offline or the server is unavailable, it continues showing the last cached
approved copy. Corrections therefore propagate to other devices without
re-importing the file, typically on their next lookup after the cache expires.

## Lookup order

For a track, MusikKu keeps this order:

1. The listener's own imported TTML.
2. Embedded lyrics from the local audio file.
3. The existing online lyric providers and their persistent cache.
4. A cached approved Community TTML document, then the shared Community
   Lyrics API.

Community lyrics remain a last-resort fallback and do not displace a local
import or a result found by the regular providers.

## File and validation limits

- Only valid TTML documents containing timed lyric text are accepted.
- The maximum imported file size is 1 MiB.
- Files are copied into app-private storage; the original document is not
  modified and no broad storage permission is requested.
- Local imports and approved community cache entries use separate directories
  and hashed filenames.
- Removing an imported TTML removes only the listener's local override; it
  does not remove a community contribution or the separate shared cache.
- Public reads and submissions are rate-limited. The review queue is capped,
  and the review endpoint returns at most twenty submissions per request.

## Operator moderation

Set `MUSIKKU_COMMUNITY_LYRICS_ADMIN_TOKEN` on the backend to a randomly
generated secret of at least 32 characters. Keep it private; never place it in
the Android app, a repository file, or a public issue.

List the ten newest submissions:

```sh
curl -H "Authorization: Bearer $MUSIKKU_COMMUNITY_LYRICS_ADMIN_TOKEN" \
  https://YOUR_SERVER/api/admin/community-lyrics/pending
```

Approve a candidate using its `trackId` and `id` from the response:

```sh
curl -X POST \
  -H "Authorization: Bearer $MUSIKKU_COMMUNITY_LYRICS_ADMIN_TOKEN" \
  https://YOUR_SERVER/api/admin/community-lyrics/TRACK_ID/SUBMISSION_ID/approve
```

Reject a candidate:

```sh
curl -X POST \
  -H "Authorization: Bearer $MUSIKKU_COMMUNITY_LYRICS_ADMIN_TOKEN" \
  https://YOUR_SERVER/api/admin/community-lyrics/TRACK_ID/SUBMISSION_ID/reject
```

A missing or shorter-than-32-character token disables moderation endpoints.
The admin token is compared in constant time and is accepted only through the
Authorization bearer header.

## Persistent deployment requirement

The server deliberately disables community storage when no data directory is
configured. Do not point it at an ephemeral filesystem: contributions and
moderation requests would disappear when the service restarts or redeploys.

The systemd/VM deployment already configures
`MUSIKKU_COMMUNITY_LYRICS_DIR=/var/lib/bitchord-jam/community-lyrics` and
uses systemd's persistent state directory. For Render, the current Free
blueprint has no persistent disk. To enable cross-device sharing there, attach
a persistent disk to the web service (Render requires a paid web service for
persistent disks), mount it at `/var/data`, and set
`MUSIKKU_COMMUNITY_LYRICS_DIR=/var/data/community-lyrics` in the service
environment. Also set the admin token in the Render dashboard. This is a
deployment configuration step and is intentionally not enabled by a code
change alone, to avoid silently storing user contributions on ephemeral disk.

Render documentation:
- Persistent disks: https://render.com/docs/disks
- Service types and Postgres lifecycle: https://render.com/docs/service-types

Spicy Lyrics' hosted service is not used as a community database. Imported
TTML is parsed by MusikKu's own parser and validated before it is accepted.
