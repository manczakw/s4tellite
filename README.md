# <img src="images/icon.svg" width="40" height="40" align="middle" alt=""> s4tellite

**Android Auto dashboards for the Audi S4 B8.5 with live Bluetooth OBD-II readings and factory rotary controls.**

[**Download the signed APK**](https://github.com/manczakw/s4tellite/releases/download/v0.26.2/s4tellite.apk) · [Install on your phone](#install-on-your-phone) · [Release 0.26.2](https://github.com/manczakw/s4tellite/releases/tag/v0.26.2) · [APK checksum](SHA256SUMS)

<a id="five-dashboards"></a>

## Android Auto · Five dashboards

Turn the dial to focus an arrow, then press to switch dashboards. **Exterior Cutaway** colours the engine by oil temperature and the gearbox by estimated transmission fluid temperature. All previews below use simulated **DEMO** readings.

![Exterior Cutaway DEMO showing oil, coolant, transmission fluid and charge air temperatures](images/cutaway.png)

| Exterior Plus | Warm-up history |
| --- | --- |
| ![Exterior Plus DEMO with four temperatures, peaks, supply voltage and phone battery](images/exterior.png) | ![Warm-up DEMO with 20 minutes of oil, coolant and gearbox temperatures](images/warm-up.png) |
| Check current and peak temperatures at a glance. | Compare oil, coolant and transmission temperatures over 5, 10 or 20 minutes. |

| Charge & timing | Track ribbon |
| --- | --- |
| ![Charge and timing DEMO with both cooler banks and six cylinders](images/charge.png) | ![Track DEMO with RPM, gear index, boost and a G-force dial](images/track.png) |
| Compare both cooler banks, ignition corrections and misfire counts. | See RPM, gear index, estimated boost and G-force. |

## On your phone

| Garage | Track |
| --- | --- |
| <img src="images/garage.png" width="320" alt="Garage DEMO with the 3D Audi S4 and four temperature tiles"> | <img src="images/phone-track.png" width="320" alt="Track DEMO with the RPM dial, gear index and boost"> |
| Drag the S4 to rotate it 360°. Tap for the cutaway or select a temperature for its history. | Switch the dial between RPM, boost and the phone’s G-force meter. |

| Diagnostics | MMI |
| --- | --- |
| <img src="images/diagnostics.png" width="320" alt="Diagnostics DEMO showing temperature ranges from a simulated session"> | <img src="images/mmi.png" width="320" alt="MMI setup with the Exterior Cutaway DEMO selected"> |
| Review temperature ranges and any emissions codes you read. Copy the last report from your phone. | Preview all five dashboards and choose which one opens in the car. |

## Install on your phone

1. On **Android 12 or later**, [download s4tellite.apk](https://github.com/manczakw/s4tellite/releases/download/v0.26.2/s4tellite.apk). Open it from **Downloads** and tap **Install** or **Update**.
2. If prompted, [allow installs](https://support.google.com/android/answer/9457058) for your browser or file manager. Turn that permission off afterwards.
3. Open **s4tellite → MMI** and tap a **DEMO** preview. You can try the dashboards without a car or scanner.

## Android Auto setup

Live readings start on the car screen. The app targets the **3.0 TFSI and DL501** with a **Vgate iCar Pro 2S** Bluetooth scanner.

**Android Auto may hide a GitHub install** under its [trusted source rules](https://developer.android.com/training/cars/testing). In-car operation is unverified for this release.

1. Park, close other OBD apps, plug in the scanner and switch on the ignition. Pair **Android-Vlink** over Bluetooth.
2. In **Garage**, tap **Allow Nearby devices**. Connect Android Auto and open **s4tellite** from the car menu. Choose **Vgate → Connect** if needed.
3. Choose **Back → Vgate → Stop** before moving.

Readings are experimental, read-only and depend on controller software. Use the factory instruments for warnings.

<a id="build-locally"></a>
<details>
<summary>Build locally</summary>

Install JDK 21, Android SDK Platform 36 and Build Tools 35.0.0. Set `JAVA_HOME` and `ANDROID_HOME`. Clone with Git to include the pinned [3D Garage model](https://github.com/manczakw/s4-b85-3d-model). GitHub’s source ZIP omits submodule contents.

```sh
git clone --recurse-submodules https://github.com/manczakw/s4tellite.git
cd s4tellite
./gradlew :app:assembleDebug
```

For an existing clone, run `git submodule update --init --recursive` after pulling. The APK includes the model for offline use.

On Windows use `gradlew.bat :app:assembleDebug`. The output is `app/build/outputs/apk/debug/app-debug.apk`. Its debug signature cannot update the signed release.

</details>

[Apache 2.0](LICENSE) · [3D model](https://github.com/manczakw/s4-b85-3d-model) · [OBDb definitions and credits](NOTICE)
