# Security Policy

## Privacy & Threat Model

DataFlow (`app.viday`) is designed to run completely offline:

- **No network access**: `android.permission.INTERNET` is not declared in `AndroidManifest.xml`, and `android:usesCleartextTraffic="false"` is enforced.
- **No cloud or device-to-device data leakage**: `android:allowBackup="false"`, `data_extraction_rules.xml`, and `backup_rules.xml` exclude SQLite history (`df.db`) and `SharedPreferences` from cloud backups and device-to-device transfers.
- **Exported receiver protection**: Background alarms (`AlarmReceiver`), boot receivers (`BootReceiver`), and `WidgetRefreshJobService` are `exported="false"`. Launcher-bound widget providers verify a per-install cryptographic nonce (`SecureRandom`) before running manual refresh actions.
- **Validated imports & links**: JSON backup imports enforce strict schema, numeric finiteness, byte-range limits, string-length caps, and control-character stripping. External browser links are restricted to `https://`.
- **No third-party analytics or crash SDKs**: Zero telemetry, zero ad networks, and zero embedded WebViews.

## Reporting a Vulnerability

If you discover a security or privacy issue in DataFlow, please open a private security advisory on GitHub or reach out via [github.com/omsn1528](https://github.com/omsn1528) with steps to reproduce. Avoid posting sensitive logs publicly before a fix is released.
