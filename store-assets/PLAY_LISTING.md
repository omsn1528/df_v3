# DataFlow: Google Play listing draft (verify every answer in Play Console yourself)

**App name (max 30):** DataFlow - Mobile Data Tracker
**Short description (max 80):** Track mobile data in your own daily window. Private, offline, no ads.
**Category:** Tools    **Contact email / website:** (yours) / https://github.com/omsn1528
**Privacy policy URL:** host PRIVACY.md publicly (for example GitHub Pages) and paste the link.

## Full description
DataFlow shows how much mobile data you have used, counted only inside the hours you choose.
Perfect for plans with free night data: count 12:00 PM to 12:00 AM and ignore the rest, or set your own
window or monthly billing cycle.

- Big, clear daily total with limit, remaining data and percentage
- Per-app mobile-data usage with icons, including hotspot (needs Usage access)
- Alerts at thresholds you choose (50%, 75%, 90%, 100% by default), each shown once per window
- Week and month charts, hourly timeline, estimated end-of-window forecast
- History with details, manual correction, CSV export, backup and restore
- Light and dark themes
- No ads, no accounts, no internet permission: your data never leaves your phone

Works with any SIM or operator. Android measures all mobile data together, so dual-SIM phones show both SIMs combined.
Figures come from Android's own statistics and may differ slightly from your operator's meter.

## Data safety form (expected answers)
- Collects or shares user data: **No** (nothing is sent off the device; no internet permission).
- Data encrypted in transit: not applicable. Data deletion: Settings > Clear history, or uninstall.
- Ads: **No**. Accounts: none. Not designed for children.

## Permission declarations
- Usage access (PACKAGE_USAGE_STATS): core feature, reads Android's mobile-data counters to compute totals and per-app usage.
  Suggested justification: "DataFlow's single purpose is measuring mobile data usage within a user-defined time window. It reads
  system network statistics only; it does not read app content or personal data and sends nothing off the device."
- POST_NOTIFICATIONS: threshold alerts the user turns on. RECEIVE_BOOT_COMPLETED: re-arms the alarm after restart.
- No exact-alarm, internet, location, SMS, contacts or accessibility permissions.

## Other Console items
- Content rating questionnaire: no user-generated content, violence, gambling or purchases (expected "Everyone").
- Target audience: adults / general, not children. Government, news, health, finance features: none.
- Graphics here: playstore-icon-512.png, playstore-feature-1024x500.png. Phone screenshots: you must take these on a device.
- Upload the signed .aab to Internal testing first. Check your account's closed-testing requirements before production.
