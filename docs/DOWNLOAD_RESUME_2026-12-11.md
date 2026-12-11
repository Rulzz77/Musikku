# Resumable downloads — 11 December 2026

## Behaviour

- YouTube progressive downloads persist a private checkpoint and continue from the saved byte offset after an ordinary network interruption or process recreation.
- The checkpoint stores a stable rendition identity and the expected byte length. Signed media URLs and request headers are never persisted.
- A resumed request must receive a valid HTTP 206 response whose Content-Range starts at the saved byte offset and reports the same total length. A changed format or rejected range causes one safe restart from byte zero; bytes from different renditions are never concatenated.
- HLS and DASH offline packages keep each fully downloaded segment. After an interruption, completed segments are reused and only the incomplete segment is fetched again. A changed manifest fingerprint invalidates the old segment set.
- Other source single-file streams without a stable validator restart from zero rather than risking a corrupt file.
- Resumable YouTube files are staged privately, tagged, then published to the private downloads folder or a hidden MediaStore row.
- Non-resumable add-on streams and local-cache copies retain the direct hidden MediaStore/.part write path, avoiding an unnecessary second full-size copy on low-storage phones.

## Background and connectivity

- The existing foreground DownloadService continues while the activity is closed and keeps its progress notification in the system notification area.
- Transient IO failures requeue the track. Workers back off progressively and pause while Android reports no validated internet connection, then continue automatically when connectivity returns.
- User cancellation deletes that track's checkpoint. Normal process/service interruption retains it.
- Android force-stop, uninstall, storage cleanup, or the operating system revoking the app's ability to run are outside the guarantee; force-stop explicitly prevents background restart until the user opens the app again.

## Safety and verification

- Range offsets, total lengths, and rendition identity are checked before appending.
- Partial bytes remain in app-private storage and are not exposed as completed music.
- Checkpoint unit tests cover same-rendition resume, changed-rendition reset, already-complete checkpoint reuse, and non-resumable source reset.
- Physical device tests are still required for network handoff, notification visibility, and vendor-specific background restrictions.
