<div align="center">
  <img src="docs/images/rimoat_banner.svg" alt="Rimoat" width="100%" />

  <p>An IR Remote application, supports various devices.</p>

  <p align="center">
    <a href="https://github.com/FreeDivers/Rimoat/stargazers"><picture><source media="(prefers-color-scheme: dark)" srcset="https://img.shields.io/github/stars/FreeDivers/Rimoat?style=flat&label=Stars&labelColor=2A3320&color=4E7F08" /><source media="(prefers-color-scheme: light)" srcset="https://img.shields.io/github/stars/FreeDivers/Rimoat?style=flat&label=Stars&labelColor=E8EDE0&color=3E6700" /><img alt="GitHub Stars" src="https://img.shields.io/github/stars/FreeDivers/Rimoat?style=flat&label=Stars&labelColor=E8EDE0&color=3E6700" /></picture></a>
    <a href="https://github.com/FreeDivers/Rimoat/releases"><picture><source media="(prefers-color-scheme: dark)" srcset="https://img.shields.io/github/v/release/FreeDivers/Rimoat?style=flat&label=Release&labelColor=2A3320&color=4E7F08" /><source media="(prefers-color-scheme: light)" srcset="https://img.shields.io/github/v/release/FreeDivers/Rimoat?style=flat&label=Release&labelColor=E8EDE0&color=3E6700" /><img alt="GitHub Release" src="https://img.shields.io/github/v/release/FreeDivers/Rimoat?style=flat&label=Release&labelColor=E8EDE0&color=3E6700" /></picture></a>
    <a href="https://github.com/FreeDivers/Rimoat/commits"><picture><source media="(prefers-color-scheme: dark)" srcset="https://img.shields.io/github/last-commit/FreeDivers/Rimoat?style=flat&label=Last%20Commit&labelColor=2A3320&color=4E7F08" /><source media="(prefers-color-scheme: light)" srcset="https://img.shields.io/github/last-commit/FreeDivers/Rimoat?style=flat&label=Last%20Commit&labelColor=E8EDE0&color=3E6700" /><img alt="Last Commit" src="https://img.shields.io/github/last-commit/FreeDivers/Rimoat?style=flat&label=Last%20Commit&labelColor=E8EDE0&color=3E6700" /></picture></a>
    <picture><source media="(prefers-color-scheme: dark)" srcset="https://img.shields.io/badge/Language-Kotlin-4E7F08?style=flat&labelColor=2A3320" /><source media="(prefers-color-scheme: light)" srcset="https://img.shields.io/badge/Language-Kotlin-3E6700?style=flat&labelColor=E8EDE0" /><img alt="Language: Kotlin" src="https://img.shields.io/badge/Language-Kotlin-3E6700?style=flat&labelColor=E8EDE0" /></picture>
    <a href="LICENSE"><picture><source media="(prefers-color-scheme: dark)" srcset="https://img.shields.io/badge/License-GPL--3.0-4E7F08?style=flat&labelColor=2A3320" /><source media="(prefers-color-scheme: light)" srcset="https://img.shields.io/badge/License-GPL--3.0-3E6700?style=flat&labelColor=E8EDE0" /><img alt="License: GPL-3.0" src="https://img.shields.io/badge/License-GPL--3.0-3E6700?style=flat&labelColor=E8EDE0" /></picture></a>
  </p>

  <p>
    <a href="README.md">简体中文</a> | English
  </p>
</div>

## Features

- Offline IR catalog matching for common home appliances (with feedback undo, 1.5s auto-sweep, and AC trial state carryover)
- Infrared signal learning via USB IR receivers, `USB IR Toy v2` / `YS-IRTM` serial modules, and supported built-in receivers
- External USB, serial (short-lived keep-alive), and audio IR blasters with persistent USB attach authorization
- Favorite multi-digit channel macros
- Material 3 Expressive UI, home screen widgets, and Quick Settings tile with lock-screen direct control

## Screenshots

<div align="center">
  <table>
    <tr>
      <td align="center"><img src="docs/images/home-v2-en.webp" alt="Remote Library" width="210" /><br /><sub>Remote Library</sub></td>
      <td align="center"><img src="docs/images/ac-remote-v2-en.webp" alt="Air Conditioner Remote" width="210" /><br /><sub>Air Conditioner Remote</sub></td>
      <td align="center"><img src="docs/images/tv-remote-en.webp" alt="TV Remote" width="210" /><br /><sub>TV Remote</sub></td>
    </tr>
    <tr>
      <td align="center"><img src="docs/images/appliance-types-v2-en.webp" alt="Appliance Types" width="210" /><br /><sub>Appliance Types</sub></td>
      <td align="center"><img src="docs/images/brands-v2-en.webp" alt="Brands" width="210" /><br /><sub>Brands</sub></td>
      <td align="center"><img src="docs/images/widgets-v2-en.webp" alt="2×2 AC Widget" width="210" /><br /><sub>2×2 AC Widget</sub></td>
    </tr>
  </table>
</div>

## Supported Languages

- 简体中文
- 繁體中文
- English
- 日本語

## Project Architecture & Local Storage

Rimoat is structured as an offline-first 11-module layered Android project (see [settings.gradle.kts](settings.gradle.kts), with layer boundaries enforced by `ModuleBoundaryTest`; all plugin and dependency versions are centralized in [gradle/libs.versions.toml](gradle/libs.versions.toml) and each library module owns its `consumer-rules.pro` R8 rules):

- **Core layers** (strictly bottom-up dependencies): `:core-model` (domain models, favorite channel macro models, and pure JVM unit tests), `:core-i18n` (localized string resources and formatting), `:core-ir` (built-in/USB/serial short-lived keep-alive/audio transmitters and IR learning including `UsbSerialIrLearner` for `USB IR Toy v2` and `YS-IRTM`), `:core-data` (Room database, offline catalog queries with Traditional Chinese `name_tw` brand names and localized keys, pure-Kotlin 103-protocol AC engine, `StaticButtonSignalGrouping`, non-blocking `RemoteCommandJournal` page-cache fast path, backup/undo, and command execution), and `:core-ui` (MD3E theme tokens, motion primitives, and shared components).
- **Feature layers** (depend only on core layers, isolated from each other): `:feature-home` (library, search, cascading filters, and unified receiver-hardware gating), `:feature-control` (universal/AC remote panels, match conclusions, favorite multi-digit channel macros, and receiver-hardware gating), `:feature-pairing` (offline catalog matching, feedback undo, 1.5s auto-sweep, and AC trial state carryover), `:feature-learning` (custom remote learning wizard), and `:feature-widget` (Jetpack Glance home screen widgets, configuration, and targeted state-diff refreshes via `WidgetRuntime`).
- **Application entry**: `:app` (Koin dependency graph in `AppModules`, `MainActivity`, `UsbAttachActivity` for persistent USB authorization, `RemoteQuickTileService` Quick Settings tile, Navigation 3 `AppNavHost`, Settings, launcher shortcuts, offline assets under `app/src/main/assets/`, and integration/Roborazzi tests).

Remotes, rooms, bundled IR catalogs, and preferences are stored 100% locally offline on the device with no cloud account, telemetry, or background uploads. The `INTERNET` and `REQUEST_INSTALL_PACKAGES` permissions are used solely when you manually trigger **Check for updates** in Settings to fetch and install GitHub Releases (direct GitHub connection only by default; third-party proxy mirrors are never contacted unless a direct connection fails and you explicitly confirm them in the update dialog):

- **Room database (`rimoat.db`, WAL mode)**: authoritative store for remotes, trash, rooms, and storage metadata; legacy file-based JSON data is migrated atomically once via `LegacyJsonToRoomMigrator`.
- **Bundled read-only offline catalogs**: `catalog_v1.db` (tracked via Git LFS, including Traditional Chinese `name_tw` brand names and localized catalog key mappings; open-source expansions include `Lucaslhm/Flipper-IRDB`, `lirc-remotes`, `smartHomeHub/SmartIR`, `bengtmartensson/GirrLib`, and `irext/database` under `MIT`), `ac_index.json`, and `ac_features.json` under `app/src/main/assets/`, paired with the pure-Kotlin parametric AC protocol engine in `:core-data` covering all 103 AC protocols, timer schedules, and extended state actions offline.
- **JSON files & lightweight preferences**: external backups (`RemoteBackup` JSON v2 with import-parity export preflight, plus Flipper `.ir` / Pronto Hex / LIRC exchange), import undo snapshots (`migration/before-import.json`), non-blocking append-only command journal (`remote-commands.json` + `.log`), widget bindings (`widgets.json`), serial IR settings (`serial_ir.json`), learning drafts (`wizard-drafts/`), and `SharedPreferences` (theme/portable prefs, cold-start launch, touchpad, transmitter/USB policy, and Android ≤12 language).

See [DESIGN.md](DESIGN.md) for UI/widget guidelines and [docs/USB_IR_PROTOCOLS.md](docs/USB_IR_PROTOCOLS.md) for external USB/serial IR protocol details.

## Build & Verification

Building requires JDK 21, Android SDK (`compileSdk 37.1`, `minSdk 24`, `targetSdk 35`), and Git LFS assets (`git lfs pull`). On Windows, replace `./gradlew` with `.\gradlew.bat`:

```bash
# Build Debug APK
./gradlew :app:assembleDebug --console=plain -q

# Run pure module unit tests (e.g., core-model)
./gradlew :core-model:testDebugUnitTest --console=plain -q

# Run targeted app unit tests
./gradlew :app:testDebugUnitTest --tests 'org.qinyan.rimoat.ModuleBoundaryTest' --console=plain -q

# Run local Roborazzi lossless WebP UI verification (baselines live in gitignored app/src/test/screenshots/)
./gradlew :app:verifyRoborazziDebug --tests 'org.qinyan.rimoat.ui.screens.HomeSearchDiscoveryRoborazziTest' --console=plain -q

# Run the shared CI core regression suite (all 11 modules' non-visual unit tests + static audits) and release lint
python -B tools/core_regression_suite.py
./gradlew :app:lintRelease --console=plain -q

# Run static audits individually
python -B tools/audit_i18n.py
python -B tools/audit_public_files.py
python -B tools/test_release_workflow.py
```

## Contributing

Feedback, suggestions, and contributions are welcome via [GitHub Issues](https://github.com/FreeDivers/Rimoat/issues) and [Pull Requests](https://github.com/FreeDivers/Rimoat/pulls).

## License

Rimoat is licensed under the [GNU General Public License v3.0 or later (`GPL-3.0-or-later`)](LICENSE). See [LICENSE](LICENSE) for the full license text.
