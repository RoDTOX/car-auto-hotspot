# Privacy Policy — Car Auto Hotspot

**Last updated:** December 10, 2026

**Car Auto Hotspot** (`com.carautohotspot.app`) is an open-source, 100% offline Android utility. We respect your privacy and do not collect, transmit, store, or share any personal data.

## 1. Data Collection

- **No personal data collected:** Car Auto Hotspot does not collect names, emails, location data, contacts, usage analytics, or crash telemetry.
- **No internet access:** The app does not request the `INTERNET` permission and never communicates with external servers.
- **Local storage only:** Your selected car Bluetooth device name/address, hotspot button label, calibration coordinates, and local activity log are stored exclusively on your device in Android `SharedPreferences` and are deleted when you uninstall the app.

## 2. Permissions & AccessibilityService API Usage

- **Bluetooth (`BLUETOOTH_CONNECT`):** Used solely to list paired Bluetooth devices and detect when your phone connects to or disconnects from your selected car.
- **AccessibilityService API (`BIND_ACCESSIBILITY_SERVICE`):** Used strictly to automate toggling Mobile Hotspot when your car connects or disconnects:
  1. Opening Quick Settings
  2. Locating the Mobile Hotspot tile matching your configured label
  3. Tapping the Hotspot tile to turn it ON or OFF
  4. Closing Quick Settings
  - The app does **not** read, record, or transmit screen content, passwords, messages, or any other user input.
- **Notifications (`POST_NOTIFICATIONS`) & Foreground Service:** Used to keep Bluetooth monitoring active reliably in the background.
- **Battery Optimization (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`):** Optional user-approved setting to prevent OEM power managers from pausing background Bluetooth detection.

## 3. Third-Party Services

Car Auto Hotspot contains **no ads**, **no third-party analytics SDKs**, and **no tracking libraries**.

## 4. Contact

For questions or support, open an issue on GitHub:
<https://github.com/RoDTOX/car-auto-hotspot/issues>
