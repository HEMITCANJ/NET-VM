# NET - VM
[English](README.MD)

## 一个 Android™ 虚拟机 —— 一部手机，两个或更多系统
手机不再只有一个可能。

NETVM 在一个普通 App 里运行安卓固件，有两种方式：

| 方式 | 是什么 | 何时使用 |
| --- | --- | --- |
| **共享内核（原生）** | 固件自身的 arm64 代码直接在手机上原生运行，不做翻译。 | arm64 固件，默认。 |
| **AEMU 虚拟硬件** | 通用引擎：打补丁的 QEMU 翻译固件指令，并模拟虚拟硬件。 | 32 位及较老的固件。 |

两种方式都在手机自身的内核之上运行客户机用户态，没有完全虚拟化的硬件模式。引擎默认按固件自动选择，现在也可以在
*设置 → 模拟 → 引擎* 中手动选择：固件无法启动的引擎、或此版本未包含的引擎会被禁用并说明原因，日后不再可用的选择会
回退到自动引擎。

分辨率、DPI、刷新率、内存、内存压力、SoC 与传感器等虚拟机设置对两种方式都生效。

## 本版本包含

- **液态玻璃主页**：KernelSU 风格的深色外壳 + iOS 26 玻璃质感 —— 整个库背后只画一张极光壁纸，机器卡片、标签栏、
  底部面板都是玻璃面板。卡片不做逐个模糊，而是半透明渐变加高光描边，滚动依然轻快。
- **恢复与刷入**（机器卡片 ⋮ → *恢复与刷入*，或设置里的 *恢复* 页签）：在虚拟机**未运行**时刷入 root 插件
  （Magisk 及其兼容分支、SuperSU、ChainsDD）、OTA 更新、recovery 镜像、boot / vendor / oem / product / system_ext
  镜像和 CSC 包，并可直接启动该虚拟机已有的 recovery（TWRP、OrangeFox、CWM 或原厂）。
- **ROM 市场**（主页横幅或商店图标）：为正式版准备的下载链接占位（`app/src/main/assets/rom-market.json`）。
  压缩包检查功能已经可用 —— 选择任意 ROM ZIP，其中的 README 会显示为介绍，预览图会显示为画廊。
- **导入**：GSI 与系统镜像、`payload.bin` ROM、Odin tar、工厂 tgz、TWRP/CWM ZIP 等；导入器会列出识别到的分区
  （system 必需，vendor / boot / vbmeta / system_ext / oem / product 可选并可模拟），文件无法判断时会询问。
- **单机设置**：分辨率与 DPI、SELinux 规则、设备映射、自定义系统属性与版本信息、ADB 与网络 ADB、完整内核模拟、
  虚拟机与手机之间的文件互导。
- **更快启动**：启动基线配置（`app/src/main/baseline-prof.txt`，由 ProfileInstaller 应用）以及整屏只绘制一次的背景。

## Root

支持 Magisk（及兼容分支）、SuperSU、ChainsDD Superuser，详见 [docs/magisk.md](docs/magisk.md)。

**暂不支持 KernelSU**：它需要客户机内有内核，而 NETVM 在用户态运行固件。App 会在“恢复”页签中如实说明，而不是
给出一个无法工作的选项。

## 构建

需要 JDK 21 与 Android SDK 36，在 `local.properties` 中指向 SDK，然后执行 `./gradlew :app:assembleDebug`。
原生工具链见 [docs/build-source.md](docs/build-source.md)。

## 致谢与许可

NETVM 源自 [AEmulator Plus](https://github.com/somerandomusernam2/AEmulator-Plus)，详见
[README_UPSTREAM.md](README_UPSTREAM.md)、[NOTICE.md](NOTICE.md) 与 [LICENSE](LICENSE)。GPL-3.0。
