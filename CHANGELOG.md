# Changelog

All notable changes to DataFlow for Android are documented in this file.

## [2.4] - 2026-12-31

### Fixed
- **2–3s Startup Crash & App Stability:** Prevented `ForegroundServiceDidNotStartInTimeException` on Android 12–16 by guaranteeing a fallback foreground notification in `LiveMonitorService`, eliminated background icon decoding races during launch, guarded `Eng.schedule()` against OEM `AlarmManager` exceptions, added dialog window-attachment checks (`safeShowDialog`) and zero-limit/zero-dimension guards, and wrapped background threads and receivers defensively.
- **Dual App & Work Profile Counting:** Fixed Dual/Clone app undercounting (`userId = 999, 95, 96`) and Work profile UID tracking (`uid >= 100_000`) in `Eng.netQuery()` by preferring complete `queryDetails` totals whenever `querySummary` omits or under-reports secondary-user traffic, and preserved package names in `resolveProfileActivity()` for system data controls.

### Changed
- **App Usage Redesign:** Streamlined the header to `App usage` + `Mobile | Wi-Fi` toggle without redundant summary lines, added a rounded search bar with inline magnifier and Filter & Sort sliders sheet, solid active period pills, and updated app cards (`total (share%)`, slim progress bar, `% foreground`, and `↓ rx · ↑ tx`).
- **Frosted Glassmorphic Home Screen Widgets:** Refreshed the `Dashboard (4×2)` dark glass widget, frosted light-amber `Compact (2×1)` widget, and `7-Day Stats (4×2)` coral-bar chart widget.
- **About & Release Packaging:** Removed the `Developer -> Always ON` row from Settings → About and configured releases to publish only signed `DataFlow-v2.4.apk` builds (no `-debug.apk` or `.aab` bundles).
