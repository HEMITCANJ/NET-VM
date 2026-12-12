# TEST_INSTRUCTIONS — NETVM Module 3 (VmInit)

Nothing in this change was compiled: the cloud sandbox has no Android SDK and Gradle cannot fetch the Android
plugin offline. Run the steps below locally, in order, and stop at the first failure.

## What changed

| File | Change |
| --- | --- |
| `app/src/main/java/app/aemu/core/VmInit.kt` | new: `VmMode`, `VmInit`, host/asset/env/launcher adapters, `VmResourceTuning` placeholder |
| `app/src/test/java/app/aemu/core/VmInitTest.kt` | new: 14 JVM tests, no Context, no device |
| `app/src/main/java/app/aemu/ui/SettingsSheet.kt` | new `VmModeSwitch` (run mode buttons) |
| `app/src/main/java/app/aemu/ui/VmActivity.kt` | `preflightOk()` before `vm.boot()` in `bootIfStopped()` |
| `app/src/main/res/values{,-zh-rCN}/strings_netvm.xml` | 11 new strings |

No C/C++, no `native/`, no `jniLibs`, no `GuestVm.kt`: **an NDK is not needed.**

## Prerequisites

- JDK 17 or 21, Android SDK with platform 36 and build-tools 36.0.0.
- `ANDROID_HOME` (or `sdk.dir` in `local.properties`).
- `gradlew` has no executable bit in this repo: always call it as `sh gradlew …`.

## 1. Compile only (fastest signal, ~1–2 min)

```sh
ANDROID_HOME=$ANDROID_HOME sh gradlew :app:compileDebugKotlin --console=plain
```

This covers all four Kotlin files. `R` is generated before this task runs, so a string that does not exist shows up
here too.

## 2. The new unit tests

```sh
ANDROID_HOME=$ANDROID_HOME sh gradlew :app:testDebugUnitTest --tests 'app.aemu.core.VmInitTest' --console=plain
```

Report: the whole output of a failure (first stack trace), or "14 tests, 0 failures".

## 3. Regression baseline

```sh
ANDROID_HOME=$ANDROID_HOME sh gradlew :app:testDebugUnitTest --console=plain
```

Baseline before this change: **1186 tests, 18 failures** (BtEmuTest, WifiEmuTest, SocProfileTest, GlIdentityTest,
Yuv420ConverterTest, HostDisplayPolicyTest, EngineAssetsX86Test, CamcorderProfilesTest, DeviceSkinTest, GuestLogTest,
LegacyFirmwareTest, LibcPropLayoutTest, SdCardSpoofTest, SinglePageGrallocTest). Do not fix those; only compare the
count. Anything above 18 is caused by this change.

## 4. Full APK (optional, slow: `packEngines`, ~134 MB debug APK)

```sh
ANDROID_HOME=$ANDROID_HOME sh gradlew :app:assembleDebug --console=plain
```

## 5. Lint (optional)

```sh
ANDROID_HOME=$ANDROID_HOME sh gradlew :app:lintDebug --console=plain
```

## If something fails

Send the first error with its file and line. The likely places, in order:

1. `SettingsSheet.kt` — `VmModeSwitch`: Compose symbols, `stringResource`, smart casts on `vm` / `current`.
2. `VmActivity.kt` — `preflightOk()`: `vm.paths` / `vm.img` / `vm.log`, `android.app.AlertDialog`.
3. `strings_netvm.xml` — a name that does not match the `R.string.*` used in Kotlin (all 11 were cross-checked by
   script, both locales, no duplicates, XML well-formed).
4. `VmInit.kt` / `VmInitTest.kt` — type mismatches against `GuestImage`, `Engine`, `Kernel64`, `VmSettings`.

## On a device (not possible in the sandbox)

- Settings → Emulation: the two run-mode buttons appear under the engine picker. A mode the firmware cannot start on
  is disabled and shows the reason.
- Starting a machine runs the check first; on failure a dialog lists what is missing and the VM log gets a
  `start-up check: …` line. Nothing in the check can stop a start it cannot prove would fail: any exception inside
  the check lets the start go on as before.
