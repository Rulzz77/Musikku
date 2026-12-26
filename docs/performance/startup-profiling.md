# Cold-start profiling

MusikKu emits named Android trace sections from `MusikKuApplication.onCreate()`.
They do not change initialization order or write timing data to disk; they appear in
a system trace only while a trace is being recorded.

## Capture a cold start

1. Install the same production variant that is used for release on the test phone.
2. Connect the phone with USB debugging and open Android Studio **Profiler**.
3. Select the MusikKu process and start a **System Trace** recording.
4. Force-stop MusikKu, then launch it from the launcher while the recording is active.
5. Stop the recording after Home is usable. Repeat at least five times, force-stopping
   before each run, and compare the median rather than the fastest run.

In the trace, search for sections prefixed with `MusikKu.`. The important spans are:

| Trace section | What it measures |
| --- | --- |
| `MusikKu.restore_locale` | Restoring the app language |
| `MusikKu.remote_config_init` | Loading the last known remote flags |
| `MusikKu.install_player_platform` | Installing the player/UI adapters |
| `MusikKu.load_auth_store` / `MusikKu.restore_account_session` | Opening and restoring account state |
| `MusikKu.load_app_settings` | Loading persisted settings |
| `MusikKu.restore_playlists` | Opening local playlist stores |
| `MusikKu.restore_playback_state` / `MusikKu.restore_library_state` | Restoring player and library state |
| `MusikKu.open_audio_cache` | Opening the Media3 audio cache |
| `MusikKu.source_registry_init` / `MusikKu.innertubex_init` / `MusikKu.canvas_cache_init` | Background service setup |
| `MusikKu.wait_for_background_init` | Time the main startup thread waits for background setup |

The three background setup sections run on the `startup-init` thread. Compare their
durations with `MusikKu.wait_for_background_init` on the main thread to see how much
of that work is on the critical path to the first Activity frame.

Record cold-start-to-first-usable-Home time as well as the section durations. Keep
network conditions and account state consistent. Do not move initialization work or
change playback/cache behavior until repeated traces identify a specific bottleneck.
No device-independent pass/fail threshold is set: use the same physical phone and
production build before and after a proposed optimization.
