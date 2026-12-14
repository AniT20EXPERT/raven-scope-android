# RavenScope Android

Native Kotlin + `WebView` Android app for RavenScope. It implements the RavenScope DSP pipeline (`Hampel` -> `EMA baseline` -> `windowed RMS` -> `coherence gate` -> `multi-AP fusion` -> `RoomState` -> `AnomalyZScore`), SQLite history, and local loopback SSE server (`http://127.0.0.1:8731/`) using Android's `WifiManager`, rendering [ravenscope/web/index.html](../ravenscope/web/index.html) inside the app.

## Build the APK for free with GitHub Actions

1. Push this repository to GitHub (public repo = unlimited free minutes; private repo = 2,000 free minutes/month).
2. Open the **Actions** tab in your GitHub repository -> **Build Android APK** (triggers automatically on push to `main`/`master`, or click **Run workflow**).
3. Download the `ravenscope-android-debug-apk` artifact zip, extract `app-debug.apk`, and install it on your Android phone (enable *Install unknown apps* when prompted).

## Using it on your phone

- Grant **Location** and **Nearby Wi-Fi devices** permissions when prompted so Android exposes Wi-Fi RSSI and nearby BSSIDs.
- Make sure your phone's **Location** toggle and **Wi-Fi** are turned on.
- Set the phone down still for the 30-second baseline calibration (or tap **Recalibrate** anytime).
- Tap **Mode: Wi-Fi** / **Mode: Sim** in the top bar to switch between live Wi-Fi RSSI sensing and the built-in physics simulator.
- *Optional for better multi-AP sensing:* In Android **Settings -> Developer options**, disable **Wi-Fi scan throttling** so neighbor AP scans refresh faster.
