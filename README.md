# OpenDeckGTG

Android app for oversize-load drivers, by Sotfar LLC. One app, two sections in the bottom bar:

- **Scales** (OpenDeck): axle weights and cargo placement. Tabs **Weighing** (start screen: Stage 2, cargo placement, Add cargo) and **Parameters** (Stage 1: trailer type, limits, empty weights). The page is `app/src/main/assets/opendeck.html`, a copy of the OpenDeckGTG web page with in-app tabs and compact controls.
- **PermitNavi** (OSL Map): permit route navigation. Tabs **Navigation** (map, maneuvers, Prev / Next) and **Permit** (permit data, rules). GPS guidance starts by itself as soon as a route file (`.osl.json`) is opened.

`applicationId` is `com.sotfar.opendeckgtg`. minSdk 26, targetSdk 34.

## Build

1. Open the folder in Android Studio, Sync Gradle, Build → Build APK(s). Or: `./gradlew assembleDebug`.
2. The APK is `app/build/outputs/apk/debug/app-debug.apk`.

Every APK must be signed with the same key, or Android refuses to install it over the old version. The key is not in this repository.

## Updates

The **⟳ Update** button (and a quiet check once a day) reads `update/latest.json` on the `main` branch:

```json
{"version": "1.0.2", "notes": "What changed", "apk": "update/OpenDeckGTG-1.0.2.apk"}
```

To ship a version:

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Build the APK with the same signing key.
3. Put it in `update/` (remove the older APK there), point `update/latest.json` at it, commit and push to `main`.

The app compares `version` with its own, downloads the APK and opens the Android installer.

## Offline road maps

PermitNavi draws OpenStreetMap roads by state (highways, secondary and county roads).
The files are on the `maps` branch (`maps/index.json`, `maps/XX.bin.gz`, ~67 MB for 50 states + DC),
read by `OfflineMaps.kt` from raw.githubusercontent.com. The permit's state downloads by itself;
Permit → Offline road maps chooses more. To refresh the data, rebuild the files with `maps/pack.py` on that branch.

## State requirements

`app/src/main/assets/state_rules.json` holds what a permit does not print but still applies:
general provisions by state (now Illinois form OPER 993, picked by width, height, length and weight)
and holiday travel restrictions by state and date (Christmas and New Year 2026-27, from the WCS Permits list).
`StateRules.kt` picks the ones for the loaded permit; the Permit tab shows them in the State requirements card.
The OSL Map planner serves the same file and shows the same card. Tests: `./gradlew testDebugUnitTest`.
