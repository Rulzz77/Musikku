# Music recognition

MusikKu's one-shot song recognizer is opened from the microphone action in the Home header.

- Recording starts only after the listener taps Identify Song and grants Android's microphone permission.
- The app captures up to eight seconds from the microphone, creates a Shazam-compatible audio fingerprint on-device, and discards the raw PCM buffer after the lookup.
- Only the fingerprint, recording duration, timestamp and timezone are sent to Shazam for matching. MusikKu does not request GPS location or run microphone capture in the background.
- The result shows the matched title, artist, album when available, artwork, and a Shazam link.
- Shazam's mobile discovery endpoint is reverse-engineered and is not a documented public developer API. It may change, throttle requests, or stop responding without notice; recognition therefore remains an optional best-effort feature.
- The signature implementation is adapted from Metrolist's GPL-3.0 ShazamSignatureGenerator. The original project is credited in the source file.

Phone checks: grant/deny microphone permission, identify a song from a nearby speaker, try a quiet/noisy environment, test with no network, leave the screen while listening, and confirm the microphone indicator stops when the recognition screen closes.
