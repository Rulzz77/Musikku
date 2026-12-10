# Third-party notices

## Upstream project attribution

MusikKu is developed from the open-source BitChord codebase:

- Upstream project: https://github.com/kushagrasinghx/BitChord
- Upstream license: GNU General Public License version 3.0 (GPL-3.0)

The upstream project's copyright notices, license text, and source attribution must remain intact where required. MusikKu's own changes and branding do not claim authorship of the original upstream work.

## Redistribution

When redistributing MusikKu or modified versions, comply with GPL-3.0, preserve applicable copyright and license notices, and provide the corresponding source code as required by the license. See [LICENSE](LICENSE).


## Kawarp-AGSL

The Android fullscreen lyrics background includes an unmodified source copy of **Kawarp-AGSL**:

- Project: https://github.com/meowarex/kawarp-agsl
- Author: meowarex, Copyright (C) 2026
- Library license: GNU Lesser General Public License v3.0 (LGPL-3.0-or-later). The full LGPL and GPL license texts are included in `licenses/kawarp-agsl/` and shipped in `app/src/main/assets/licenses/`.
- Vendored engine source: `sharedUi/src/androidMain/java/dev/kawarp/KawarpEngine.java`. The engine source is kept unmodified; MusikKu integrates it from Compose.
- The engine incorporates the Kawarp rendering technique from https://github.com/better-lyrics/kawarp, Copyright better-lyrics, under the MIT License. See `licenses/kawarp-agsl/THIRD-PARTY.md` and the shipped asset copy for the full notice.
