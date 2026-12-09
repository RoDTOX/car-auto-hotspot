<div align="center">

# 📡 Car Auto Hotspot

<p align="center">
  <img src="https://readme-typing-svg.demolab.com?font=Fira+Code&weight=600&size=16&pause=1000&color=2563EB&center=true&vCenter=true&width=640&lines=Automatic+Wi-Fi+Hotspot+for+Your+Car;Bluetooth+Connect+ON+%E2%80%A2+Disconnect+Auto-OFF;Hybrid+Engine%3A+Shizuku+%2B+Accessibility+Service;Smart+Calibration+Wizard+%2B+Pick+by+Tap;100%25+Local+%E2%80%A2+No+Cloud+%E2%80%A2+No+Subscriptions" alt="Typing SVG" />
</p>

<p align="center">
  <b>⚡ Seamless automatic Mobile Hotspot whenever you get in your car — install once, calibrate once, forget it.</b><br/>
  <i>Built in native Kotlin for Android 10–16 (tested on ColorOS 16 / Oppo Find X8 Pro). 100% offline with zero ads, zero tracking, and zero 7-day paywalls.</i>
</p>

<!-- Project Status & Specs -->
<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square" alt="License" /></a>
  <img src="https://img.shields.io/badge/Platform-Android%2010--16-3DDC84.svg?style=flat-square&logo=android&logoColor=white" alt="Android" />
  <img src="https://img.shields.io/badge/Language-Kotlin-7F52FF.svg?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Operation-100%25%20Local%20%26%20Free-success.svg?style=flat-square" alt="Local" />
  <img src="https://img.shields.io/badge/Engine-Hybrid%20(Shizuku%20%2B%20A11y)-2563EB.svg?style=flat-square" alt="Hybrid" />
  <img src="https://img.shields.io/badge/Unit%20Tests-11%2F11%20Passing-brightgreen.svg?style=flat-square" alt="Tests" />
</p>

<!-- Quick Navigation Bar -->
<p align="center">
  <a href="#-key-benefits">🌟 <b>Benefits</b></a> •
  <a href="#-how-it-works">💡 <b>How It Works</b></a> •
  <a href="#-quick-start">🚀 <b>Quick Start</b></a> •
  <a href="#-first-time-phone-setup">📱 <b>Phone Setup</b></a> •
  <a href="#technical-specifications">🛠️ <b>Tech Specs</b></a>
</p>

</div>

---

## 🌟 Key Benefits

<table>
  <tr>
    <td width="50%" valign="top">
      <b>🚗 Works With Any Car</b><br/>
      Detects when your phone connects to your car's Bluetooth (EVs, infotainment systems, or hands-free units) and starts Mobile Hotspot automatically — no manual swiping required.
    </td>
    <td width="50%" valign="top">
      <b>⏱️ Smart Auto-OFF With Debounce</b><br/>
      Automatically turns off Mobile Hotspot when you leave the car, with a configurable disconnect delay (0s / 5s / 15s / 30s / 60s) so brief Bluetooth hiccups never drop your connection.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <b>🔀 Hybrid Control Engine</b><br/>
      Uses <b>Shizuku</b> for instant silent background toggling when available, and seamlessly falls back to a calibrated <b>Accessibility Service</b> on any stock, unrooted Android phone.
    </td>
    <td width="50%" valign="top">
      <b>🎯 Built-In Calibration &amp; Pick by Tap</b><br/>
      Includes a one-time Calibration Wizard that learns your phone's exact Quick Settings tile signature (ON vs OFF), validates real hotspot activation, and auto-selects Accessibility click or gesture tap.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <b>🩺 Clean 2-Mode UI &amp; Health Checks</b><br/>
      Guided 5-step onboarding on first run, followed by a clean minimal Dashboard that automatically checks permissions, Bluetooth, Accessibility, and Battery Keep-Alive on every open.
    </td>
    <td width="50%" valign="top">
      <b>🛡️ 100% Local, Open Source &amp; Private</b><br/>
      No internet permission required, no analytics, no accounts, and no recurring subscriptions. All configuration stays strictly on your device.
    </td>
  </tr>
</table>

---

## 💡 How It Works

```text
 ┌─────────────────────────┐       Bluetooth ACL        ┌──────────────────────────────────────────┐
 │   Car Bluetooth Audio   │───(Connect / Disconnect)──►│  BluetoothMonitorService (Foreground)    │
 └─────────────────────────┘                            │  • Deduplicates rapid BT events          │
                                                        │  • Configurable disconnect debounce      │
                                                        └────────────────────┬─────────────────────┘
                                                                             ▼
                                                        ┌──────────────────────────────────────────┐
                                                        │          HotspotOrchestrator             │
                                                        │  1. Check live Hotspot state (avoid flip)│
                                                        │  2. Try Shizuku silent toggle (optional) │
                                                        │  3. Fallback -> Calibrated Accessibility │
                                                        └──────────┬───────────────────┬───────────┘
                                                                   ▼                   ▼
                                                        ┌──────────────────┐ ┌─────────────────────┐
                                                        │ Shizuku Service  │ │ Quick Settings Tile │
                                                        │ (Silent / Shell) │ │ Click / Gesture Tap │
                                                        └──────────────────┘ └─────────────────────┘
```

1. **Enter Your Car:** Phone connects to your selected car Bluetooth device -> `HotspotOrchestrator` checks if Hotspot is already ON; if OFF, enables it via Shizuku or calibrated Quick Settings tile and automatically dismisses the shade.
2. **Leave Your Car:** Bluetooth disconnects -> starts the debounce countdown (default `15s`). If you reconnect before the timer expires, shutdown is cancelled; otherwise Hotspot is cleanly turned OFF.

---

## 🚀 Quick Start

### 1. Build & Install via CLI (Recommended for Android 13–16)

Installing via `adb install` automatically bypasses Android 13–16 *Restricted Settings* for Accessibility Services:

```powershell
# Run unit tests & build Debug APK
.\gradlew.bat testDebugUnitTest assembleDebug

# Install on connected phone via ADB
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

### 2. Build Signed Release APK

Create an untracked `keystore.properties` in the project root pointing to your `.jks` keystore:

```properties
storeFile=car-auto-hotspot-release.jks
storePassword=YOUR_PASSWORD
keyAlias=carautohotspot
keyPassword=YOUR_PASSWORD
```

Then run:

```powershell
.\gradlew.bat assembleRelease
```

### 3. Open in Android Studio

Open the repository root directly in Android Studio, allow Gradle Sync to finish, and press **Run** on your connected Android device.

---

## 📱 First-Time Phone Setup

1. **Permissions:** Allow **Bluetooth** (`BLUETOOTH_CONNECT`) and **Notifications** (`POST_NOTIFICATIONS`) in Step 1.
2. **Accessibility Service:** Tap **Open** in Step 2 and enable **Car Auto Hotspot** under *Downloaded apps*.
   - *Note (Manual APK sideload on Android 13–16):* If the toggle is greyed out, go to **Settings -> Apps -> Car Auto Hotspot -> 3 dots (top-right) -> Allow restricted settings**, then return to Accessibility.
3. **Select Your Car & Keep-Alive:** Pick your car's Bluetooth device in Step 3 and allow unrestricted background battery usage in Step 4 (recommended on Oppo ColorOS, Xiaomi HyperOS, and Samsung OneUI).
4. **Calibrate Hotspot Button:** Make sure your **Personal hotspot** tile is on page 1 of Quick Settings, then tap **Calibrate** (or **Pick by Tap** to auto-detect its exact label). Use **Test ON** / **Test OFF** to confirm, then tap **Done**.

---

<details id="technical-specifications">
<summary>🛠️ <b>Click here for Technical Specifications &amp; Project Structure</b></summary>

<br/>

### Specifications

| Property | Value |
|---|---|
| **Application ID** | `com.carautohotspot.app` |
| **Minimum SDK** | Android 10 (API 29) |
| **Target / Compile SDK** | Android 15 (API 35) — tested on Android 16 / ColorOS 16 |
| **Language & UI** | Kotlin 2.0, Material 3 (Adaptive Daylight EV Blue & Midnight Slate), ViewBinding |
| **Background Service** | `ForegroundService` (`foregroundServiceType="connectedDevice"`) + `BOOT_COMPLETED` |
| **Unit Tests** | JUnit 4 (`CalibrationValidatorTest` — 11 positive & negative test cases) |

### Repository Structure

```text
car-auto-hotspot/
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── aidl/com/carautohotspot/app/IShizukuHotspotService.aidl
│       │   ├── java/com/carautohotspot/app/
│       │   │   ├── bluetooth/   # BluetoothMonitorService, BluetoothEventReceiver, BootReceiver
│       │   │   ├── data/        # AppPrefs (settings, calibration profile, ring-buffer log)
│       │   │   ├── hotspot/     # CalibrationValidator, HotspotOrchestrator, Accessibility & Shizuku
│       │   │   └── ui/          # MainActivity (Setup Wizard + Minimal Dashboard + Health Check)
│       │   └── res/             # Material 3 Light/Dark themes, vectors, XML layouts
│       └── test/
│           └── java/com/carautohotspot/app/hotspot/CalibrationValidatorTest.kt
├── build.gradle.kts
├── settings.gradle.kts
└── README.md
```

</details>
