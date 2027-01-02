# Music recognition

MusikKu's one-shot song recognizer is opened from the microphone action in the Home header.

- Recording starts only after the listener taps Identify Song and grants Android's microphone permission.
- The app prefers native 16 kHz mono PCM capture and an unprocessed microphone source where Android supports it, then falls back to 44.1/48 kHz and resamples on-device.
- Recognition is progressive: MusikKu asks Shazam at about 2.2, 3.8, 5.5, 7.5 and 10 seconds. It keeps at most one lookup in flight, stops recording immediately after a match, and spaces requests to avoid hammering the endpoint. Raw PCM remains in memory only and is discarded after the lookup.
- Only the fingerprint and minimal request metadata are sent to Shazam. The request includes a fixed placeholder location required by the reverse-engineered endpoint; it is not read from the device and does not represent the listener's position. MusikKu does not request GPS permission or run microphone capture in the background.
- After a match, MusikKu automatically returns to the existing Search tab and searches YouTube Music with the recognized title and artist. The resulting MusikKu tracks can be played or added to the queue using the app's existing actions.
- Shazam's mobile discovery endpoint is reverse-engineered and is not a documented public developer API. It may change, throttle requests, or stop responding without notice; recognition therefore remains an optional best-effort feature.
- The signature implementation is adapted from Metrolist's GPL-3.0 ShazamSignatureGenerator and can now accept uneven audio chunks without losing partial fingerprint windows. The existing one-shot signature is kept stable by a deterministic fixture test.
- SongRec was evaluated as an alternative fingerprint backend. Audile's integration uses a native Rust library (songrecfp) and reports a small improvement over its previous Vibra backend, not a measured improvement over MusikKu's current Metrolist-derived Kotlin generator. Without a same-audio accuracy comparison, MusikKu keeps its existing generator for now rather than adding native ABI binaries without proven benefit.

Phone checks: grant/deny microphone permission, identify a song from a nearby speaker, try a quiet/noisy environment, test with no network, leave the screen while listening, and confirm the microphone indicator stops when the recognition screen closes.
