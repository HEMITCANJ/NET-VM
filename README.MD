# NET - VM
[中文](README_CN.MD)

## An Android™ virtual machine — two or more systems on one phone
The phone is not here, there's only one possibility.

NETVM runs Android firmware inside a normal app, in two ways:

| Way | What it is | When it is picked |
| --- | --- | --- |
| **Shared kernel (native)** | The firmware's own arm64 code runs natively on the phone; nothing is translated. | arm64 firmware, the default. |
| **AEMU virtual hardware** | The universal engine: a patched QEMU translates the firmware and the virtual hardware is emulated. | 32-bit and older firmware. |

Both ways run the guest's userspace on the phone's own kernel; there is no fully virtualized hardware mode. The engine is
picked automatically from the firmware, and *Settings → Emulation → Engine* now picks it by hand: an engine this
firmware cannot start, or one this build does not carry, stays disabled and says why, and a choice that stops being
possible later falls back to the automatic one.

The machine settings (resolution, DPI, refresh rate, RAM, memory pressure, SoC and sensors) apply to both.

## What is in this build

- **Liquid glass home**: KernelSU-style dark shell with iOS 26 glass surfaces — one aurora wallpaper behind the whole
  library, glass machine cards, glass tab bar and sheets. No per-card blur: the cards are translucent gradients with a
  light rim, so scrolling stays cheap.
- **Recovery & flash** (machine card ⋮ → *Recovery & flash*, or the *Recovery* tab in the settings): flash root
  packages (Magisk and compatible forks, SuperSU, ChainsDD), OTA updates, a recovery image, boot/vendor/oem/product/
  system_ext images and CSC packages into a machine that is **not running**, and boot straight into the recovery the
  machine has (TWRP, OrangeFox, CWM or stock).
- **ROM Market** (banner on the home screen, or the storefront icon): a placeholder for the download links that arrive
  with the release (`app/src/main/assets/rom-market.json`). Its archive inspector is already live — pick any ROM ZIP and
  the README becomes the description and the preview images are shown as a gallery.
- **Import**: GSI and system images, `payload.bin` ROMs, Odin tar, factory tgz, TWRP/CWM ZIPs and many more; the
  importer lists what it found (system is required, vendor / boot / vbmeta / system_ext / oem / product are optional and
  can be emulated) and asks when a file does not say what it is.
- **Per-machine controls**: resolution and DPI, SELinux rules, device mapping, custom system properties and build
  fingerprint, ADB and network ADB, full kernel simulation, file import/export between the machine and the phone.
- **Faster start**: a startup baseline profile (`app/src/main/baseline-prof.txt`, applied by ProfileInstaller) and a
  backdrop that is drawn once for the whole screen.

## Root

Magisk (and compatible forks), SuperSU and ChainsDD Superuser are supported; see [docs/magisk.md](docs/magisk.md).

**KernelSU is not available**: it needs a kernel inside the guest, and NETVM runs the firmware in userspace. The app says
so in the Recovery tab instead of offering an option that cannot work.

## Build

JDK 21 and Android SDK 36, `local.properties` pointing at the SDK, then `./gradlew :app:assembleDebug`.
See [docs/build-source.md](docs/build-source.md) for the native toolchain.

## Credits and license

NETVM grows out of [AEmulator Plus](https://github.com/somerandomusernam2/AEmulator-Plus) — see
[README_UPSTREAM.md](README_UPSTREAM.md), [NOTICE.md](NOTICE.md) and [LICENSE](LICENSE). GPL-3.0.
