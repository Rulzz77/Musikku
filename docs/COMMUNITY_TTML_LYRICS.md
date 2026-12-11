# Community TTML lyrics

MusikKu supports local TTML imports and cross-device community contributions.
A community submission enters a review queue first; only an operator-approved
version is served to other listeners.

## Import and submit

1. Open the expanded player and open **Lyrics**.
2. Open the lyrics source drawer.
3. Choose **Import & submit community TTML** and select a timed `.ttml` file.
4. MusikKu validates the file, saves it in app-private storage, then submits a
   copy for community review.

The local copy takes effect immediately for the importing listener and remains
available offline. Older local imports are not uploaded automatically.

## Approved community lyrics

New uploads and corrections go into a pending queue. An operator reviews each
candidate and either approves or rejects it. Approving a correction replaces
the current public version and preserves up to ten previous versions per track.
Rejecting a candidate never changes the live version.

Android keeps a separate community cache and refreshes it every five minutes
on the next community fallback lookup. If the server is unavailable, the last
cached approved version continues to work offline.

The community source remains a last-resort fallback. Local imported lyrics,
embedded lyrics, and ordinary provider results keep their existing priority.

## Supabase Free storage

The recommended free deployment uses a Supabase Free PostgreSQL project.
Approved lyrics, pending submissions, and correction history are stored in
PostgreSQL, not on the Render filesystem. Render can restart or redeploy without
deleting community data.

Create a Supabase project, open **SQL Editor**, and run the complete migration
from `backend/communitylyrics/supabase.sql`. The migration creates three tables
and narrowly-scoped RPC functions. Row Level Security is enabled and direct
access from `anon` and `authenticated` roles is revoked.

In Render, set these environment variables:

- `MUSIKKU_COMMUNITY_LYRICS_SUPABASE_URL`: the Supabase project URL.
- `MUSIKKU_COMMUNITY_LYRICS_SUPABASE_SECRET_KEY`: the Supabase
  `sb_secret_...` key from Settings > API Keys. A legacy `service_role` JWT is also accepted. This is backend-only and must never be added to
  the Android app, GitHub commits, screenshots, or public issues.
- `MUSIKKU_COMMUNITY_LYRICS_ADMIN_TOKEN`: a separate random secret of at
  least 32 characters used for the moderation endpoints.

When Supabase credentials are configured, the backend uses Supabase instead
of the local directory. If they are not configured, the local store is enabled
only when `MUSIKKU_COMMUNITY_LYRICS_DIR` points at a durable directory.
There is no in-memory or ephemeral fallback.

## Admin moderation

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

The admin token must be at least 32 characters. Moderation requests use a
constant-time bearer-token comparison and never expose the secret in URLs.

## Free-plan limitations

Supabase Free currently includes a 500 MB database. This is ample for a modest
community lyrics catalogue, but it is not unlimited. Keep the pending queue
bounded and monitor database usage.

Supabase may pause a Free project after roughly seven days of low activity.
The data is retained and the project can be resumed from the Supabase Dashboard,
but community lookups will be unavailable while it is paused. Free projects do
not include automatic database backups; export periodic backups manually with
the Supabase CLI and keep them somewhere safe.

Reference:
- https://supabase.com/pricing
- https://supabase.com/docs/guides/platform/free-project-pausing
- https://supabase.com/docs/guides/platform/backups
