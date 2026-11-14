# DataFlow

**DataFlow** (`app.viday`) is an offline Android mobile data monitor built to track usage only within the hours or billing cycle you choose. It declares no internet permission, includes no ads or telemetry, and keeps every counter strictly on your device.

## Key Features

- **Home Dashboard**: Consumption ring, remaining/exceeded quota, summary cards (*Yesterday / Last cycle*, *Average*, *This month*, *Highest*), and an expandable details panel with live download/upload speed.
- **Flexible Schedules & Quota Rules**:
  - Track **Daily windows** (e.g. daytime caps or free-night tracking, plus an optional second daily window) or a **Monthly billing cycle** (`1`–`28`).
  - Optional **weekend custom limits** and **unused data rollover** capped at 1x base quota.
- **Dual-SIM, Wi-Fi & App Usage**:
  - Switch between **SIM 1**, **SIM 2**, or **Combined**, plus a **Mobile / Wi-Fi** toggle in Apps and Analytics.
  - Inline app search, sorting (*Total*, *Background*, *Foreground*, *Name*), small-trace grouping (`< 100 KB`), rename, usage correction, and hide/unhide management.
- **Native Home-Screen Widgets**:
  - **Dashboard (4×2)**, **Compact (2×1)**, and **Daily Usage 7-Day Stats (4×2)** with Dark, Light, Auto, Glass, Material You accent themes, and optional number masking.
- **History, Alerts & Backups**:
  - Inspect hourly timelines, adjust or delete history entries, configure threshold alerts (`1%`–`300%`) and live status notifications, export CSV, and back up or restore validated JSON files.

## Permissions

- **Usage access** (`PACKAGE_USAGE_STATS`, optional): Reads Android's system network statistics for exact totals, per-app breakdown, and hourly charts. Without it, DataFlow uses `TrafficStats` counter snapshots.
- **Phone state** (`READ_PHONE_STATE`, optional): Used only to label active SIM slots (`SIM 1` / `SIM 2`).
- **Notifications** (`POST_NOTIFICATIONS`, optional): Used only for threshold alerts and the optional live status notification.
- **Boot / Time change receivers**: Re-arms scheduled window checks after reboot or clock changes.

## Build & Release

Requires **JDK 21**, **Android SDK 36** (`minSdk 26`), and Gradle `9.3.1` (wrapper included).

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
```

### Signed Release Builds (`dataflow-upload.jks`)

Create an untracked `keystore.properties` file in the project root (or set `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` in environment variables):

```properties
storeFile=/path/to/dataflow-upload.jks
storePassword=your-store-password
keyAlias=dataflow-upload
keyPassword=your-key-password
```

Then build and verify the signed release APK (and optional AAB):

```bash
./gradlew assembleRelease bundleRelease -PrequireReleaseSigning=true
```

For GitHub Actions (`DataFlow_2.1_project`), configure these four encrypted repository secrets before pushing a `v*` tag:
- `KEYSTORE_BASE64`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

## Security, Privacy & License

- See [SECURITY.md](SECURITY.md) and [PRIVACY.md](PRIVACY.md).
- **License**: Copyright (c) 2026 Always ON (`omsn1528`). [All Rights Reserved](LICENSE).
