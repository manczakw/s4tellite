# <img src="images/icon.svg" width="40" height="40" align="middle" alt=""> s4tellite

**Android Auto dashboards for the Audi S4 B8.5 with live Bluetooth OBD-II readings and factory rotary controls.**

Five panels show temperatures, boost and engine speed on the car’s existing screen. The app targets the 3.0 TFSI engine and DL501 gearbox. Turn the dial to focus an arrow, then press to switch panels.

[**Download the signed APK**](https://github.com/manczakw/s4tellite/releases/download/v0.23.2/s4tellite.apk) · [Release and source code](https://github.com/manczakw/s4tellite/releases/tag/v0.23.2) · [APK checksum](SHA256SUMS)

**Using the car screen?** Save the APK in Downloads and follow the [Android Auto setup](#android-auto-setup) before opening it. For the [phone preview](#phone-preview), you can open the APK directly.

![Exterior Cutaway DEMO showing engine oil and transmission temperatures on the drivetrain](images/cutaway.png)

## How it works

The **app runs on your Android phone**. A Vgate iCar Pro 2S Bluetooth OBD-II scanner plugs into the car’s diagnostic port. The phone reads the scanner over Bluetooth and sends the dashboard to the car through Android Auto. You can use wireless Android Auto and the scanner together. Nothing needs to be installed on the car.

**Try it without a car** by opening **Preview five panels · DEMO** on your phone. The images here use simulated readings. The cutaway above colours the engine by oil temperature and the gearbox by estimated transmission fluid temperature. The axles and rear differential are illustrations.

| Exterior Plus | Warm-up history |
| --- | --- |
| ![Exterior Plus DEMO with four temperatures, peaks, supply voltage and phone battery](images/exterior.png) | ![Warm-up DEMO with 20 minutes of oil, coolant and gearbox temperature history](images/warm-up.png) |
| Check current and peak temperatures, phone battery and supply voltage. | Compare oil, coolant and transmission temperatures over 20 minutes. |

| Charge & timing | Track ribbon |
| --- | --- |
| ![Charge air DEMO with both cooler banks, six ignition corrections and misfire counters](images/charge.png) | ![Track DEMO with an RPM ribbon, gear index, boost and a G-force dial](images/track.png) |
| Compare both cooler banks and check ignition corrections and misfires by cylinder. | See RPM, gear index, estimated boost and the phone’s G-force dial. |

## Android Auto setup

On **Android 12 or later**, download **s4tellite.apk** from the [release assets](https://github.com/manczakw/s4tellite/releases/tag/v0.23.2). Leave it in **Downloads**. The ZIP and tar.gz files contain source code.

An ordinary APK install worked on the phone but left s4tellite out of the car launcher. The following **no-root** setup worked with an earlier build on a Samsung phone. It uses two independent tools. This public build still needs an in-car check.

> **Before you start** — Shizuku grants powerful debugging access. [UnknownAuto](https://github.com/GitMag/UnknownAuto/blob/v1.7/README.md) uses it to make Android report Google Play as the installer of a GitHub APK. This is unofficial, outside [Google’s supported installation process](https://developer.android.com/training/cars/testing), and may stop working after updates. Only proceed if you trust both tools. Keep Play Protect enabled and stop if a security check blocks installation.

### 1. Start Shizuku

1. Disconnect from the car, join a trusted Wi-Fi network and install [Shizuku](https://shizuku.rikka.app/download/). No computer is needed.
2. Enable **Developer options** on the phone. On Samsung, open **Settings → About phone → Software information** and tap **Build number** seven times.
3. In Shizuku, find **Start via Wireless debugging**, tap **Pairing** and allow notifications.
4. Open **Settings → Developer options → Wireless debugging**. Turn it on, open its details and select **Pair device with pairing code**.
5. Leave the code visible. Pull down the notification shade on the same phone and enter the six digits in Shizuku’s notification. Keep the code private.
6. Return to Shizuku, tap **Start** and check for **Shizuku is running**. If pairing fails, see the [Shizuku guide](https://shizuku.rikka.app/guide/setup/).

### 2. Install s4tellite with UnknownAuto

1. Download **UnknownAuto-1.7.apk** from [UnknownAuto 1.7 → Assets](https://github.com/GitMag/UnknownAuto/releases/tag/v1.7) and open it. If prompted, temporarily allow **Install unknown apps** for the browser or file manager opening that file.
2. Open **UnknownAuto → Load APK or XAPK** and select **Downloads → s4tellite.apk**. Verify the package is `dev.s4tellite` and the version is `0.23.2`.
3. Tap **Install**. If prompted, authorize **UnknownAuto** in Shizuku and allow UnknownAuto to install apps. Confirm Android’s **Install** or **Update** prompt. Let security scans finish.
4. Check the result in UnknownAuto. On the phone, open **Android Auto → Customize launcher** and enable **s4tellite** if listed. Reconnect Android Auto to refresh the car menu.

### 3. Remove temporary access

In Shizuku, revoke UnknownAuto’s authorization and stop the service. In **Wireless debugging → Paired devices**, forget the Shizuku pairing you just created, then turn off wireless debugging. Restore the **Install unknown apps** permissions you changed. Keep the car and scanner paired.

For a future update, start Shizuku again and select the new signed APK in UnknownAuto. If Android reports a signature conflict, check the package and signing source before removing a working installation.

## Phone preview

For the demo alone, open **s4tellite.apk** from Downloads and tap **Install**. If prompted, temporarily allow **Install unknown apps** for the app opening the APK, then turn it off afterwards. Open **s4tellite → Preview five panels · DEMO**. The preview needs neither helper app, Bluetooth permission nor a scanner.

## Connect to the car

1. Park, plug in the scanner and switch on the ignition. Close other diagnostic apps. Pair **Android-Vlink** in the phone’s Bluetooth settings.
2. Open **s4tellite**, tap **Allow Nearby devices** and grant access. Check that the app shows **Android-Vlink paired**.
3. Connect Android Auto and select **s4tellite** from the car’s app menu. Live readings start from the car session. If auto-connect is off, choose **Vgate → Connect** and return to a dashboard.
4. Use **Back** to open the menu. Choose **Vgate → Stop** before moving.

**Missing from the car menu?** Check UnknownAuto’s result and the phone’s launcher list. If you opened the APK directly, follow the [Android Auto setup](#android-auto-setup). Android Auto’s own **Unknown sources** switch doesn’t apply to Car App Library apps like s4tellite.

Readings are experimental and read-only. Availability depends on controller software. Transmission fluid temperature, boost and cylinder corrections need independent verification. Use the factory instruments for warnings.

## Build locally

Install **JDK 21**, Android SDK **Platform 36** and **Build Tools 35.0.0**. Set `JAVA_HOME` and `ANDROID_HOME` to the JDK and SDK directories. The included Gradle wrapper downloads dependencies on the first build.

```sh
git clone --branch v0.23.2 --depth 1 https://github.com/manczakw/s4tellite.git
cd s4tellite
./gradlew :app:assembleDebug
```

On Windows use `gradlew.bat :app:assembleDebug`. Copy `app/build/outputs/apk/debug/app-debug.apk` to the phone and open it as above. A local debug build uses a different signing key and cannot update the signed release in place.

[Code map and checks](AGENTS.md) · [Source index](llms.txt) · [Apache 2.0](LICENSE) · [OBDb signal definitions and third-party credits](NOTICE)
