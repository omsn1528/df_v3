# DataFlow 2.2 — Smooth In-App Updates, Fast Startup Cache & History Cleanup

This plan fixes the Android package signature conflict so updates install cleanly in-place, adds an automatic GitHub-backed in-app update system with changelog preview and download progress bar, limits History to the last 30 days, streamlines Settings text to match your screenshots, adds a version build date in About, and removes startup and tab-switching lag via two-phase loading and caching.

## User Review & Critical Decisions

> [!IMPORTANT]
> **Why `"App not installed as package conflicts with an existing package"` happened**:
> 1. GitHub Actions did not restore `debug.keystore` before running `assembleDebug`, so every CI run generated a brand-new random debug signing key that conflicted with any prior debug install.
> 2. Android strictly blocks installing an APK over an existing copy if their signing certificates differ (`debug` key vs `release` upload key, or an older local key).
>
> **One-time migration note**: Once this update restores deterministic `debug.keystore` signing and standardizes upgrades on a single consistent keystore track with auto-incremented `versionCode`, you will only ever need to replace any older mismatched install once (by uninstalling the old mismatched build before installing the new signed release APK). From that release onward, every in-app update will match the installed certificate and upgrade smoothly in-place.

- **History Retention (30 Days)**: History will display and retain only the last **30 days** of recorded windows (pruning older records automatically) rather than showing 70+ rows.
- **Signature-Matched In-App Updates**: The updater checks the currently installed app's signing certificate SHA-256 against the release metadata and automatically downloads the compatible signed APK directly inside DataFlow (with a fallback prompt only if Android blocks unknown-app installs).
- **Startup & Loading Speed**: Cached usage summaries and app metadata hydrate the screen immediately on open, while heavy `NetworkStatsManager` queries and background maintenance run asynchronously without blocking the UI.

---

## 1. Overview & Core Concept

- **What It Does**: Transforms DataFlow into a fast-opening, self-updating offline data monitor where every launch feels instant, History stays crisp at 30 days, Settings stays uncluttered, and new GitHub releases can be reviewed, downloaded with a live progress bar, and installed right inside the app.
- **Target Experience**: Opening DataFlow shows today's percentage ring, data used, and charts on frame 1 without waiting on system stats backfills; opening Settings reveals clean labels and a "Check for updates" control alongside the version date in About.

---

## 2. User Experience & Visual Design

### Settings & About Polish
- **Removed Clutter Subtitles** *(controls preserved 100%)*:
  - Remove `"Quota, schedule, theme, widgets & backups"` under the **Settings** header.
  - Remove `"Controls \"This month\" on Home & Analytics"` under **Month starts on day**.
  - Remove `"Nothing OS & Pixel style widgets · Tap to add directly to your home screen"` under **Home Screen Widgets**.
- **Renamed Alert Toggle**: Rename `"Threshold alerts"` to **`"Data usage alerts"`**.
- **About Section Enhancements**:
  - Show **`Version`** (e.g. `2.2`) and a new **`Build date`** row (injected cleanly at build time).
  - Add **`Check for updates`** row right in **SIM, Monitoring & Alerts / About** showing current status and tapping through to the in-app updater sheet.

### In-App Update Flow (Auto Popup + Manual Check)
1. **Automatic Check on Launch**: Shortly after the Home UI finishes its instant load, a lightweight non-blocking background request checks the latest GitHub release manifest (`latest-update.json`). If a newer `versionCode` is available (and wasn't snoozed for that exact version), an interactive bottom-sheet popup appears.
2. **Update Sheet UI**:
   - Displays new version badge (`v2.2`), release date, and compatible APK size.
   - **View Changelog** toggle/panel showing formatted release notes generated automatically from recent repository commits.
   - **Update Now** primary button -> switches smoothly into an inline **determinate progress bar (`0% – 100%`)** with downloaded MB / total MB and status (`Downloading…` → `Verifying…` → `Installing…`).
   - **Install Permission Handling**: If Android's `"Install unknown apps"` permission is not yet enabled for DataFlow, guides the user directly to Android's toggle and resumes installation cleanly.
   - **Later / Skip** button so the user is never forced away from their data view.

### History 30-Day View & Lag Analysis
- **Why 70 Records Appeared & Caused Slowness**:
  - Enabling the second daily window doubled `finalizeNet` backfill to `70` windows (`Cycle.list(70)`), and the database never pruned old windows—meaning `historyView()` constructed 70+ nested card layouts, progress bars, and `Drawable` ripples every time History opened, while `load()` re-queried up to 70 windows from `NetworkStatsManager` whenever stale.
- **Optimization**: Strictly retain and show only the last **30 days** (pruning rows older than 30 days in SQLite and limiting backfill to 30 days), drastically shrinking view inflation time and storage queries.

---

## 3. Key Product Decisions & Trade-Offs

- **Decision 1: Deterministic Signing + Auto-Matched Release Manifest (`latest-update.json`)**
  - *Chosen Approach*: Restore the repository's deterministic debug keystore in CI for debug builds, keep the release keystore (`dataflow-upload.jks`) as the primary upgrade track, auto-bump `versionCode` cleanly on releases, and publish a lightweight `latest-update.json` containing `versionCode`, `versionName`, `buildDate`, `signedCertSha256`, `debugCertSha256`, download URLs, and commit changelog.
  - *Why*: Eliminates signature mismatches across consecutive CI builds and guarantees the in-app updater picks a compatible APK before downloading.
  - *Alternatives Considered*: Parsing GitHub HTML/API without a manifest — fragile, rate-limited (`403`), and lacks certificate fingerprints.

- **Decision 2: Instant Startup Snapshot Cache + Two-Phase Loading**
  - *Chosen Approach*: Persist a compact snapshot of the active window's totals and quota so `onCreate` renders Home immediately, load app icons/labels via an in-memory cache, batch hourly stats in a single `NetworkStatsManager.queryDetails` pass (replacing 24 sequential IPC calls), and defer history backfill & widget updates behind the active tab render.
  - *Why*: Turns first-open-of-day stalls into an instantaneous frame-1 render while keeping live stats accurate within milliseconds.
  - *Alternatives Considered*: Blocking on `finalizeNet` before `runOnUiThread` — caused noticeable multi-second delays on cold opens.

- **Decision 3: Scoped Network Permission for Updates Only**
  - *Chosen Approach*: Declare `INTERNET` and `REQUEST_INSTALL_PACKAGES` strictly for checking and downloading official updates from `github.com/omsn1528/df_v3`, and update the Privacy sheet wording transparently.
  - *Why*: Required for direct in-app APK downloading without sending users out to GitHub in a browser.

---

## 4. Technical Architecture & Data Strategy

```
┌──────────────────────────────────────────────────────────────────────┐
│                         DataFlow App Launch                          │
└───────────────┬──────────────────────────────────────┬───────────────┘
                │ Frame 1 (<16ms)                      │ Background
                ▼                                      ▼
┌───────────────────────────────┐      ┌───────────────────────────────┐
│  Warm Snapshot + Memory Cache │      │   Two-Phase Data Refresh      │
│  • Active window totals & %   │      │   1. Live query + cached      │
│  • Last 30 days list          │      │      PackageManager icons     │
│  • Cached app names/icons     │      │   2. Update active UI tab     │
└───────────────┬───────────────┘      │   3. Defer 30d prune/backfill │
                │                      │      + batched hourly scan    │
                ▼                      └───────────────┬───────────────┘
┌───────────────────────────────┐                      │
│   Instant Home / Apps Render  │                      ▼
└───────────────────────────────┘      ┌───────────────────────────────┐
                                       │  In-App GitHub Updater        │
                                       │  • Fetch latest-update.json   │
                                       │  • Match app signing SHA-256  │
                                       │  • Show popup + changelog     │
                                       │  • Stream APK + progress bar  │
                                       │  • Launch FileProvider install│
                                       └───────────────────────────────┘
```

### Interactive Component & State Mapping
- **Startup & Tab Hydration**: Reads cached `Usage` & `Day` snapshot synchronously at startup → fires Phase 1 async query (`Eng.live` + active tab period + cached app icons) → refreshes UI → runs Phase 2 (`finalizeNet` capped to 30 days, SQLite pruning, and widget hub sync) in parallel background queue.
- **History Retention**: SQLite retention helper removes records older than 30 days (`now - 30d`) on backfill and restore, and `historyView()` caps displayed windows to the last 30 days.
- **In-App Updater State Machine**: `IDLE` → `CHECKING` → `UP_TO_DATE` / `AVAILABLE(manifest)` → `DOWNLOADING(bytes, totalBytes)` → `VERIFYING(magic + size + cert)` → `READY_TO_INSTALL(FileProvider Uri)` / `ERROR(retry)`.
- **CI Release Pipeline**: Restores `debug.keystore` from `debug.keystore.base64` before `assembleDebug`, verifies APK signing certificates (`apksigner`), computes cert SHA-256 fingerprints, builds structured changelog from git history, and uploads `latest-update.json` alongside the signed release APK, signed AAB, and debug APK.
