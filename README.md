# Tesla Auto Hotspot (Android)

Aplicatie Android nativa (Kotlin) care porneste automat Mobile Hotspot-ul cand telefonul se conecteaza prin Bluetooth la masina Tesla si il opreste automat la deconectare.

Optimizata pentru **Oppo Find X8 Pro (ColorOS 16 / Android 16)**, cu arhitectura **Hybrid**:

1. **Shizuku (optional)** — daca Shizuku ruleaza si are permisiune, incearca activarea directa in background.
2. **Accessibility Service (principal / fallback)** — deschide Quick Settings (sau Tether Settings ca fallback), verifica starea curenta a Hotspot-ului si apasa toggle-ul doar daca este necesar. Fara abonament, fara limite de 7 zile.

## Functionalitati

- Selectare device Bluetooth target din lista de dispozitive paired (evidentiaza automat device-urile care contin `Tesla`).
- Monitorizare in background prin Foreground Service (`connectedDevice`) + repornire automata la boot.
- Auto-off la deconectare cu intarziere configurabila (debounce 5s / 15s / 30s / 60s) pentru a evita opririle false.
- Detectie stare curenta Hotspot (evita toggle-ul invers daca Hotspot-ul este deja pornit/oprit).
- Cuvinte cheie configurabile pentru tile-ul de Hotspot (preconfigurat pentru ColorOS in Engleza si Romana: `Personal hotspot`, `Hotspot personal`, `Mobile Hotspot`, `Wi-Fi hotspot`, `Hotspot`).
- Butoane de **Test Turn ON** / **Test Turn OFF** + jurnal de evenimente direct in aplicatie.

## Build si Instalare

### Varianta 1: Android Studio

1. Deschide folderul `D:\_git\tesla-auto-hotspot` in Android Studio.
2. Lasa Gradle Sync sa descarce dependentele si Android SDK Platform 35.
3. Conecteaza telefonul prin USB (cu USB Debugging activat) si apasa **Run**.

### Varianta 2: Linie de comanda + ADB (Recomandat pe Android 13-16)

Instalarea prin `adb install` ocoleste automat blocarea "Restricted Settings" de pe Android 15/16 pentru Accessibility Service:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

## Configurare pe Oppo Find X8 Pro (ColorOS 16)

1. **Accessibility Service**:
   - Daca ai instalat APK-ul manual (nu prin `adb install`), mergi la *Settings -> Apps -> App management -> Tesla Auto Hotspot -> 3 puncte dreapta sus -> Allow restricted settings*.
   - Activeaza serviciul din *Settings -> Accessibility & convenience -> Accessibility -> Downloaded apps -> Tesla Auto Hotspot*.
2. **Quick Settings Tile**:
   - Asigura-te ca tile-ul **Personal hotspot** (sau **Hotspot personal**) este pe prima pagina din Quick Settings (control center).
3. **Mentinere in background (ColorOS)**:
   - Apasa butonul **Battery Optimization** din aplicatie si seteaza *Allow background activity* (fara restrictii).
   - Optional: din *Recents*, apasa cele 3 puncte de pe fereastra aplicatiei si alege **Lock** pentru a preveni inchiderea de catre ColorOS.
4. **Shizuku (optional, pentru mod 100% invizibil)**:
   - Daca folosesti aplicatia Shizuku, porneste-o prin Wireless Debugging si acorda permisiunea din sectiunea Shizuku a aplicatiei. Daca Shizuku nu ruleaza (de ex. dupa reboot), aplicatia trece automat pe Accessibility Service.
