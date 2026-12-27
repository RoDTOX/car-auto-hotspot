<div align="center">

# 📡 Car Auto Hotspot

<p align="center">
  <img src="https://readme-typing-svg.demolab.com?font=Fira+Code&weight=600&size=16&pause=1000&color=2563EB&center=true&vCenter=true&width=640&lines=Automatic+Wi-Fi+Hotspot+for+Your+Car;Bluetooth+Connect+ON+%E2%80%A2+Disconnect+Auto-OFF;Works+on+Any+Stock+Android+Phone+(No+Root);100%25+Local+%E2%80%A2+No+Ads+%E2%80%A2+No+Subscriptions" alt="Typing SVG" />
</p>

<p align="center">
  <b>⚡ Automatic Mobile Hotspot whenever you get in your car — install once, calibrate once, forget it.</b><br/>
  <i>100% free and offline Android app (Android 10–16). Zero cloud, zero ads, zero 7-day paywalls.</i>
</p>

<p align="center">
  <a href="https://github.com/RoDTOX/car-auto-hotspot/releases/latest"><img src="https://img.shields.io/badge/Download-Latest%20APK-2563EB?style=for-the-badge&logo=android&logoColor=white" alt="Download Latest APK" /></a>
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square" alt="License" /></a>
  <a href="https://github.com/RoDTOX/car-auto-hotspot/releases/latest"><img src="https://img.shields.io/github/v/release/RoDTOX/car-auto-hotspot?label=Version&color=2563EB&style=flat-square" alt="Latest Release" /></a>
  <img src="https://img.shields.io/badge/Platform-Android%2010--16-3DDC84.svg?style=flat-square&logo=android&logoColor=white" alt="Android" />
  <img src="https://img.shields.io/badge/Operation-100%25%20Local%20%26%20Free-success.svg?style=flat-square" alt="Local" />
</p>

<p align="center">
  <a href="#-key-benefits">🌟 <b>Benefits</b></a> •
  <a href="#-screenshots">📱 <b>Screenshots</b></a> •
  <a href="#-how-to-install">📥 <b>Install</b></a> •
  <a href="#-first-time-setup">⚙️ <b>Setup</b></a> •
  <a href="#-how-it-works">💡 <b>How It Works</b></a> •
  <a href="#developer-build">🛠️ <b>Build From Source</b></a>
</p>

</div>

---

## 📱 Screenshots

<p align="center">
  <img src="docs/dashboard.png" alt="Car Auto Hotspot Dashboard" width="250" />
  &nbsp;&nbsp;
  <img src="docs/setup.png" alt="Car Auto Hotspot Quick Setup" width="250" />
  &nbsp;&nbsp;
  <img src="docs/advanced.png" alt="Car Auto Hotspot Advanced & Activity Log" width="250" />
</p>

---

## 🌟 Key Benefits

<table>
  <tr>
    <td width="50%" valign="top">
      <b>🚗 Works With Any Car</b><br/>
      Turns on Mobile Hotspot automatically when your phone connects to your car's Bluetooth (EVs, infotainment units, hands-free kits).
    </td>
    <td width="50%" valign="top">
      <b>⏱️ Smart Auto-OFF With Delay</b><br/>
      Turns Hotspot off automatically when you leave the car, with a configurable delay (0s / 5s / 15s / 30s / 60s) to ignore brief Bluetooth drops.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <b>🎯 1-Minute Calibration Wizard</b><br/>
      Automatically learns your phone's exact Quick Settings Hotspot button (supports <i>Pick by Tap</i> and validates real Hotspot activation).
    </td>
    <td width="50%" valign="top">
      <b>🛡️ 100% Private &amp; Free Forever</b><br/>
      No internet permission, no accounts, no tracking, and no subscriptions. Optional <b>Shizuku</b> mode for silent background toggling.
    </td>
  </tr>
</table>

---

## 📥 How to Install

Download the ready-to-install APK from [**Releases**](https://github.com/RoDTOX/car-auto-hotspot/releases/latest) and choose one of the two methods below:

### Option 1 — Direct on Phone (No PC)

1. Open [**Latest Release**](https://github.com/RoDTOX/car-auto-hotspot/releases/latest) on your phone and download `CarAutoHotspot-v<YY.MM.DD.NN>.apk`.
2. Tap the downloaded APK and choose **Install** (allow *Install unknown apps* if prompted).
3. **Android 13–16 only (one-time step for Accessibility):**
   Go to **Settings -> Apps -> Car Auto Hotspot -> 3 dots (top-right) -> Allow restricted settings**.

### Option 2 — Via PC & USB (ADB — skips Restricted Settings)

Connect your phone via USB with *USB Debugging* enabled and run:

```bash
adb install -r CarAutoHotspot-v<YY.MM.DD.NN>.apk
```

---

## ⚙️ First-Time Setup

Open **Car Auto Hotspot** and complete the 5-step guided setup once (~1 minute):

1. **Bluetooth & Notifications** — tap **Allow**.
2. **Accessibility Service** — tap **Open** and enable **Car Auto Hotspot** under *Downloaded apps*.
3. **Your Car Bluetooth** — tap **Select** and pick your car from paired devices.
4. **Background Keep-Alive** — tap **Allow** so your phone does not pause the app in the background.
5. **Calibrate Hotspot Button** — ensure **Personal hotspot** is on page 1 of Quick Settings, tap **Calibrate** (or **Pick by Tap**), verify with **Test ON / Test OFF**, then tap **Done**.

---

## 💡 How It Works

```text
 [Car Bluetooth] ──(Connect)──► [BluetoothMonitorService] ──► [HotspotOrchestrator]
                                                                 ├── Shizuku (if active, silent)
                                                                 └── Calibrated Quick Settings Tile
 [Car Bluetooth] ──(Disconnect + 15s debounce)──────────────► Auto-OFF Mobile Hotspot
```

---

<details id="developer-build">
<summary>🛠️ <b>For Developers: Build From Source &amp; Tech Specs</b></summary>

<br/>

- **Package:** `com.carautohotspot.app` • **Min SDK:** 29 (Android 10) • **Target SDK:** 35 (tested on Android 16 / ColorOS 16)
- **Stack:** Kotlin 2.0, Material 3 (Adaptive EV Blue & Midnight Slate), ViewBinding, JUnit 4 (11 unit tests)

```powershell
# Run unit tests & build Debug APK
.\gradlew.bat testDebugUnitTest assembleDebug

# Build signed Release APK (requires local keystore.properties)
.\gradlew.bat assembleRelease
```

</details>
