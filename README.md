<p align="center">
  <sub><b>Offline Mobile Data &amp; Cycle Monitor</b></sub>
</p>

# DataFlow for Android

<p align="center">
  <strong>Private, zero-bloat mobile data &amp; quota monitor for Android</strong><br>
  Track usage only inside your custom <b>Daily windows</b> or <b>Monthly billing cycle</b>.<br>
  Local-only counters, real-time spike detection, native home widgets, and signed in-app GitHub updates.
</p>

<p align="center">
  <a href="https://github.com/omsn1528/df_v3/releases/latest">
    <img src="https://img.shields.io/github/v/release/omsn1528/df_v3?label=Latest%20Release&color=3DB2FF&style=for-the-badge" alt="Latest Release">
  </a>
  <img src="https://img.shields.io/badge/Android-7.0%2B%20(API%2024)-0E8F63?style=for-the-badge&logo=android&logoColor=white" alt="Android 7.0+">
  <img src="https://img.shields.io/badge/Kotlin-Target%20SDK%2036-141E33?style=for-the-badge&logo=kotlin&logoColor=3DB2FF" alt="Kotlin Target SDK 36">
  <img src="https://img.shields.io/badge/Widgets-3%20Native%20Home%20Widgets-0A84E6?style=for-the-badge" alt="3 Native Home Widgets">
</p>

<p align="center">
  <a href="https://github.com/omsn1528/df_v3/issues">
    <img src="https://img.shields.io/badge/Report%20a%20Problem-Open%20GitHub%20Issue-24324D?style=for-the-badge&logo=github&logoColor=white" alt="Report a Problem on GitHub">
  </a><br>
  <sub>Have an issue or feature idea? <a href="https://github.com/omsn1528/df_v3/issues"><b>Open an issue on GitHub</b></a></sub>
</p>

---

## Screenshots

<table align="center">
  <tr>
    <td align="center" valign="top" width="33%">
      <img src="docs/screenshots/home-dashboard.jpg" alt="Home Dashboard" width="235"><br>
      <b>Home Dashboard</b><br>
      <sub>Quota ring, summary cards &amp; live status</sub>
    </td>
    <td align="center" valign="top" width="33%">
      <img src="docs/screenshots/app-usage.jpg" alt="App Usage" width="235"><br>
      <b>App Usage</b><br>
      <sub>Foreground/background mobile &amp; Wi-Fi breakdown</sub>
    </td>
    <td align="center" valign="top" width="33%">
      <img src="docs/screenshots/settings.jpg" alt="Settings" width="235"><br>
      <b>Settings &amp; Schedules</b><br>
      <sub>Quota limits, cycles, app controls &amp; alerts</sub>
    </td>
  </tr>
</table>

---

## Requirements

- **OS:** Android 7.0+ (API 24 or higher)
- **CPU Architecture:** Universal APK — compatible with **BOTH 64-bit ARM (`arm64-v8a`) and 32-bit ARM (`armeabi-v7a`)**, plus `x86` / `x86_64` *(DataFlow uses pure Kotlin DEX bytecode with zero native `.so` libraries, so one signed APK fits nearly every phone; dedicated 32-bit / 64-bit APKs are split automatically via `-PsplitAbiApks=true` only when needed)*
- **Recommended Download:** **`DataFlow-v2.4.apk`** from [**Releases**](https://github.com/omsn1528/df_v3/releases/latest)
- **Memory & Storage:** Lightweight native Android UI (< 15 MB installed footprint, 30-day rolling history)
- **Permissions:**
  - **Usage access (`PACKAGE_USAGE_STATS`, optional):** Enables exact system network stats, per-app usage, SIM filtering, and hourly charts (falls back cleanly to `TrafficStats` snapshots without it)
  - **Notifications (`POST_NOTIFICATIONS`, optional):** Enables threshold alerts, smart spike warnings, and the optional live status bar notification
  - **Phone state (`READ_PHONE_STATE`, optional):** Labels active SIM slots (`SIM 1` / `SIM 2`)
  - **Install unknown apps (optional):** Required only when installing signed updates directly inside the app

---

## Quick Start & Usage Guide

### 1. Install & Grant Optional Usage Access
1. Download and install **`DataFlow-v2.4.apk`** from [**Releases**](https://github.com/omsn1528/df_v3/releases/latest).
2. Complete the quick setup wizard—grant **Usage access** for exact carrier-grade totals and per-app tracking, plus **Notifications** for quota and spike alerts.
3. **Battery Optimization:** Set DataFlow to **Unrestricted** if you enable ongoing live status notifications or Smart High Usage Detection.

### 2. Configure Your Data Limit & Window Schedule
1. Open **Settings → General & Schedule**.
2. Set your **Data limit** (e.g., `2.00 GB`) and pick **Daily** or **Monthly** counting mode:
   - **Daily mode:** Track only specific hours (e.g., daytime `06:00 – 23:00`), optionally enable a **Second daily window**, **Weekend custom limit**, or **Carry over unused data** (capped at 1× base quota).
   - **Monthly mode:** Pick your exact billing reset day (`1`–`28`) and reset hour.

### 3. Monitor Per-App Usage & Analytics
- Switch to **Apps** to sort by *Total*, *Background*, *Foreground*, or *Name*, filter by **Mobile / Wi-Fi**, search inline, rename apps, apply manual corrections, or hide noisy entries.
- Open **Analytics** and **History** to inspect hourly timelines and rolling **30-day** history charts.

### 4. Add Native Home Screen Widgets
Open **Settings → Home Screen Widgets** to pin any of DataFlow's 3 widgets directly to your launcher:
- **Dashboard (4×2)** — Live quota gauge, remaining MB/GB, and SIM indicator
- **Compact (2×1)** — Minimal pill with percent used and remaining quota
- **7-Day Stats (4×2)** — Last 7 daily/cycle bars at a glance, supporting *Dark*, *Light*, *Auto*, *Glass*, and *Material You* accent themes

### 5. Stay Up to Date In-App
- Open **Settings → About → Check for updates** (or accept the automatic startup prompt when a new GitHub release drops).
- Review the changelog, download the signed APK with a live progress bar, verify its signing certificate & SHA-256 digest automatically, or snooze reminders (*Later*, *Tomorrow*, *In 3 days*, *Next week*, or *Skip version*).

---

## Features

- **Home Dashboard:** Consumption ring, remaining/exceeded quota, *Yesterday / Last cycle*, *Average*, *This month*, *Highest* cards, and expandable live download/upload speed diagnostics.
- **Flexible Quota & Rollover Rules:** Daily custom-hour windows, optional second daily window, monthly billing cycles (`1`–`28`), weekend overrides, and unused data rollover.
- **Smart High Usage Detection (`SmartUsageEngine.kt`):** Learns normal per-app mobile rates locally and alerts cleanly when an app spikes abnormally (e.g., *"YouTube is using data rapidly"*), with *STOP APP DATA* / *OK* feedback.
- **Configurable Data Usage Alerts:** Toggleable percentage alerts (`1%`–`300%`) plus auto-enabling live ongoing status notification at custom thresholds.
- **Dual-SIM, Dual Apps, Wi-Fi & Per-App Controls:** Switch between *All*, *SIM 1*, or *SIM 2*, toggle Mobile vs. Wi-Fi, automatically track Dual/Clone & Work profile apps, and group small `< 100 KB` traces.
- **Fast Caching & 30-Day History Cap:** Batched hourly queries and lightweight snapshot caching keep cold-start loads fast while capping history storage to 30 days.
- **Backups & Exports:** Export clean CSV reports or back up and restore validated JSON snapshots (plus Compare Sources diagnostics).
- **Signed In-App GitHub Updater (`AppUpdater.kt`):** Fetches `latest-update.json` from the rolling `latest` release, verifies APK SHA-256 and signing certificate match, downloads with live progress, and launches Android `PackageInstaller`.

---

## Architecture

- **UI & App Shell (`app/src/main/kotlin/app/viday/`):**
  - `MainActivity.kt` — Native View-based 5-tab UI (*Home*, *Apps*, *Analytics*, *History*, *Settings*), scroll-position state retention, onboarding wizard, and in-app updater sheet
  - `Ui.kt` — Theme palettes (`Pal`), vector icons (`IconView`), custom `RingView`, and Material-friendly rounded drawables
- **Tracking, Smart Alerts & Persistence:**
  - `Eng.kt` & `DataMath.kt` — `NetworkStatsManager` / `TrafficStats` aggregation, dual-SIM resolution, hourly bucketing, and byte/unit math
  - `Core.kt` & `Db.kt` — Schedule windows, rollover rules, threshold evaluation, and SQLite 30-day rolling history store
  - `LiveMonitorService.kt`, `SmartMonitorController.kt`, `SmartUsageEngine.kt` — Ongoing live notification and on-device spike baseline learner
  - `Receivers.kt` — Boot and clock-change schedule restoration
- **Widgets & In-App Updater:**
  - `WidgetProviders.kt`, `WidgetCore.kt`, `WidgetConfigActivity.kt` — 3 configurable launcher widgets (`4×2` Dashboard, `2×1` Compact, `4×2` 7-Day Stats)
  - `AppUpdater.kt` — GitHub `latest-update.json` fetcher, SHA-256 & certificate verifier, `PackageInstaller` launcher, and reminder snooze store

---

## Building & Releasing

- **Requirements:** **JDK 21**, **Android SDK 36** (`minSdk 24`), **Gradle 9.3.1** (wrapper included).
- **Unit Tests, Lint & Debug APK:**
  ```bash
  ./gradlew testDebugUnitTest lintDebug assembleDebug
  ```
- **Signed Release APK (plus optional 32-bit / 64-bit ABI Splits):**
  Configure untracked `keystore.properties` (see `keystore.properties.example`) or repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD`:
  ```bash
  ./gradlew assembleRelease -PrequireReleaseSigning=true
  # Add -PsplitAbiApks=true to emit dedicated 64-bit (arm64-v8a), 32-bit (armeabi-v7a), x86_64 & universal APKs
  ```
- **Automated GitHub Releases:** Every push to `main` builds unit tests, signs the release APK with `dataflow-upload.jks`, verifies certificates via `apksigner`, generates `SHA256SUMS.txt`, `latest-update.json` (with `abiVariants` support when split), and structured `RELEASE_NOTES.md`, and publishes to the rolling `latest` release.

---

## Privacy

Usage stats, per-app baselines, history records, and schedules remain strictly offline on your device. Network access is used exclusively when checking for or downloading signed app updates from GitHub Releases. See [PRIVACY.md](PRIVACY.md), [SECURITY.md](SECURITY.md), and [LICENSE](LICENSE).
