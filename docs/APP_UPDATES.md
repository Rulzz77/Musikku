# MusikKu app updates and versioning

## Public version format

The app displays a three-part version: `X.Y.Z`. Every digit is from 0 to 9.
The next public release starts at `1.0.0`. Android's `versionCode` is a
separate, monotonically increasing integer and must never be reset; the first
`1.0.0` build continues from code 160 to 161.

For this project, the requested rollover sequence is:

- `1.0.1` through `1.0.9`
- then `1.1.1` through `1.1.9`
- then `1.2.1` and so on
- after `1.9.9`, continue with `2.1.1`

The release workflow rejects versions that are not exactly three single-digit
segments. When preparing a release, update `musikkuVersionName` and increase
`musikkuVersionCode` in the root `build.gradle.kts`. Keep the existing
application ID and release signing key so Android installs the update over the
existing app without losing its local data.

## Optional and mandatory update policy

The app reads `remote-config.json` from the repository's public raw GitHub URL.
This is separate from the APK release and does not require a new app build just
to change update policy.

Example optional policy:

```json
"update": {
  "mode": "optional",
  "minimumSupportedVersion": "0.0.0",
  "message": ""
}
```

Example mandatory policy for all installs below 1.1.1:

```json
"update": {
  "mode": "mandatory",
  "minimumSupportedVersion": "1.1.1",
  "message": "Pembaruan penting. Silakan perbarui MusikKu untuk melanjutkan."
}
```

- `optional`: users can choose Later and continue using the app.
- `mandatory`: users below `minimumSupportedVersion` see a non-dismissible
  full-screen update overlay; Back, tapping outside, and Later cannot bypass it.
- Users already at or above the minimum are not locked.
- The mandatory gate is fail-open if the app cannot obtain a newer release with
  a verified APK asset. This prevents a network/configuration outage from
  permanently stranding a user.
- Publish the matching GitHub Release and APK assets for the minimum version.
  The updater selects the device ABI APK, falls back to universal, and verifies
  GitHub's SHA-256 digest before handing the APK to Android's installer.

Increase `revision` in `remote-config.json` whenever changing the remote
configuration so devices can recognize a newer config. Keep the default mode
optional unless a specific release is intentionally mandatory.
