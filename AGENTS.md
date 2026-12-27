# Working on s4tellite

Start with the [README](README.md) for the five dashboards, hardware, setup and limitations. This is a Kotlin phone app that projects to Android Auto. It targets the Audi S4 B8.5 3.0 TFSI with a DL501 gearbox and the Vgate iCar Pro 2S. The installable package is `dev.s4tellite`. The [Kotlin sources](app/src/main/java/dev/s4tellite/reader) use the namespace `dev.s4tellite.reader`.

## Find the right code

| Task | Start here |
| --- | --- |
| Phone tabs | `SetupActivity.kt` switches between `PhoneGarage.kt`, `PhoneTrack.kt`, `PhoneDiagnostics.kt` and `PhoneConfig.kt`. |
| 3D exterior | `GarageModel.kt` reads the bundled GLB. `GarageModelView.kt` and `GaragePainter.kt` render it on the phone. |
| Phone setup and DEMO | `SetupActivity.kt` handles permissions. `CockpitActivity.kt` previews panels or mirrors the current car session. |
| Missing readings or disconnects | `VgateSession` in `LiveService.kt` owns the connection. `Vgate.kt` selects the paired scanner. `LiveSession.kt` handles retries and polling. |
| Refresh rate | `PollSchedule.kt` selects groups by panel. Trace each `Channel.kt` value through `TemperaturePoller.kt` and `Monitor.kt` before changing the schedule. |
| Sensor decoding | `ElmCoolant.kt` checks advertised PIDs. `AudiComparison.kt` holds the controller matches and fixed Audi requests. `UdsFrames.kt` and `IntakeFrames.kt` validate replies. |
| Dashboard layout | `Cockpit.kt` defines `PanelFrame`. `PanelDesign.kt` lays out each dashboard. `CockpitRenderer.kt` draws it. `Drivetrain.kt` colours the cutaway. |
| Rotary navigation | `PanelScreen.kt` exposes the host actions. `SurfaceStrip.kt` checks room beside them. Check with controls visible and hidden. |

For example, to investigate a blank coolant reading, trace `Query.COOLANT` to `Channel.COOLANT` in `TemperaturePoller.kt`, then check sample expiry in `Monitor.kt` before editing the renderer. The gearbox reply has its own channel.

## Preserve these behaviours

- Keep vehicle access read-only. Check advertised support and controller compatibility on each connection. Never probe guessed identifiers, clear faults, change coding or run actuator tests.
- Keep unavailable and expired values distinct from zero. Keep simulated readings visibly labelled **DEMO** and isolated from real sessions. Document sources, units and uncertainty when changing a conversion.
- Use synthetic examples. Keep vehicle identifiers, pairing details, raw replies, personal images and signing material out of Git. Preserve the [upstream credits](NOTICE).
- Always source the Garage model from the pinned HTTPS submodule at `models/s4-b85`. Gradle packages only its `s4_b85.glb`. Never commit a second GLB to the app repository. When changing the pin, update the model revision in [NOTICE](NOTICE) and verify the APK against the checked-out model.

## Verify changes

Use the [local build prerequisites](README.md#build-locally) and run the wrapper from the repository root.

```sh
git submodule update --init --recursive
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

This source snapshot ships without unit test sources. If Gradle reports `NO-SOURCE`, say that no tests ran. Check all five panels in the phone preview. For car changes, report wireless launch, dial, press, Back, Stop and reconnect separately after a parked hardware test. A preview or simulator cannot confirm them.

Keep local builds under `app/build/`. The signed APK and `SHA256SUMS` belong to the published release. The [release workflow](.github/workflows/release.yml) checks and uploads existing files. It does not compile or sign the app.
