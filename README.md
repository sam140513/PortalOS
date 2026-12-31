<p align="center">
  <img src="assets/portalos-logo.svg" alt="PortalOS" width="96" height="96">
</p>

<h1 align="center">PortalOS</h1>

<p align="center">
  Run unmodified iOS natively on Android inside a single app.<br>
  Side-by-side <strong>iOS 27.2.1</strong> &amp; <strong>iOS 18.7.2</strong> · Turnip / Vulkan GPU up to 120 Hz · No root · No CPU emulation.
</p>

<p align="center">
  <a href="https://github.com/sam140513/PortalOS/releases/latest"><strong>Download Latest APK</strong></a> ·
  <a href="#supported-systems">Supported Systems</a> ·
  <a href="#requirements">Requirements</a> ·
  <a href="docs/architecture.md">Architecture</a> ·
  <a href="KNOWN-ISSUES.md">Known Issues</a>
</p>

---

**PortalOS** runs unmodified Apple OS user spaces directly on your phone's arm64 CPU inside an ordinary Android app — no flashing, no root, and no instruction emulation. A lightweight compatibility kernel (`ikernel`) intercepts guest system calls via `seccomp` and translates Metal to Vulkan via `reims-vgpu` + `metal2vulkan`.

> **Contains no Apple software.** PortalOS downloads official firmware images directly from Apple's servers onto your device during setup.

## Highlights

- **Side-by-Side Multi-OS Hub:** Install and switch between **iOS 18.7.2** (`files/ios18/`) and **iOS 27.2.1** (`files/`) — plus iPadOS, macOS, watchOS, tvOS, HomeView, and visionOS — each in its own isolated folder without wiping data.
- **Hardware Vulkan / Turnip GPU (up to 120 Hz):**
  - Unlocked **120 Hz** mode on high-refresh panels (including Snapdragon 6 Gen 3 / Adreno 710 via Turnip `SYSMEM`).
  - Real **iOS 18.7.2 Turnip GPU** support using an `IOS_MIN=18.0` / `wire-version-3` Metal bundle.
  - Native `2×` iPhone XR scaling (`828×1792` → `414×896 pt`) and fixed single-header fixed-point touch input for iOS 18.
- **Custom First-Launch Onboarding:** Checks ABI, LSE atomics, Linux kernel version, RAM, Vulkan/GPU support, and realistic storage (`~30 GB` for iOS 27.2.1, `~22 GB` for iOS 18.7.2) before downloading firmware directly from Apple.
- **Liquid Glass Hub & Controls:** Hero launcher card, live GPU badge, lock-on-exit with a glass **Resume Menu** (*Return to iOS*, *Settings*, *Stop*), screen-pinning & immersive defaults, and quick smoothness presets.
- **Wallpaper Studio:** 60 FPS animated live & car wallpapers inside PortalOS, PNG export to iOS Files, and a real iOS Lock Screen `.tendies` PosterBoard gallery installer.
- **Software Passcode & App Sideloading:** Built-in software KeyStore/KeyBag passcode support for iOS 27, `.ipa` sideloading, and an integrated catalog of open-source apps.

## Supported Systems

| System | Device | Build | Status | Download | Free Storage |
| --- | --- | --- | --- | --- | --- |
| **iOS 27.2.1** | iPhone 14 | `24B156` | Default, hardware GPU (up to 120 Hz) | ~11.4 GB | ~30 GB |
| **iOS 18.7.2** | iPhone XR | `22H124` | Hardware Turnip/Vulkan GPU (side-by-side) | ~8.7 GB | ~22 GB |
| **iPadOS 27.2.1** | iPad mini (6th gen) | `24B156` | Supported | ~10.5 GB | ~30 GB |
| **macOS 27.2.1** | MacBook Air (M1) | `26B131` | Experimental | ~14 GB | ~65 GB |
| **watchOS 27.2** | Apple Watch Series 9 | `24S118` | Experimental | ~5 GB | ~24 GB |
| **tvOS 27.3** | Apple TV 4K (3rd gen) | `24K312` | Experimental | ~5 GB | ~26 GB |
| **HomeView 27.3** | Apple HomeView | `24V669` | Experimental | ~7.4 GB | ~29 GB |
| **visionOS 27.2.1** | Apple Vision Pro | `24N124` | Experimental (single display) | ~12.3 GB | ~45 GB |

## How It Works

1. **`ikernel` (`kernel/`, C++20)** stands in for XNU, handling BSD syscalls, Mach traps/IPC/MIG, `kqueue`, pthread workqueues, IOKit, and IOSurface over shared memory.
2. **`fwprep` (`tools/fwprep/`, Go + cgo LZFSE)** unpacks IPSW AEA/APFS images directly on the device, builds the IOKit device-tree registry, prepares the dyld shared cache, and applies build-specific CPU/compositor patches (including 25 verified `22H124` patches for iOS 18.7.2).
3. **Metal on Vulkan (`gpu/`)** bridges guest Metal calls through `reims-vgpu` and `metal2vulkan` onto Android Vulkan / Mesa Turnip / PanVK.
4. **Android Shell (`app/`, Java + Kotlin/Compose)** hosts the display relay, touch/stylus/keyboard/controller input, audio, sensors, onboarding, Hub UI, wallpaper studio, and `.ipa` installer.

## Requirements

| Requirement | Details |
| --- | --- |
| **Architecture** | `arm64-v8a` with LSE atomics |
| **Kernel** | Linux 4.19+ (5.13+ or PAC-backported 5.10 GKI on PAuth cores) |
| **Memory** | 6 GB RAM minimum (8 GB+ recommended) |
| **Storage** | ~30 GB free for iOS 27.2.1 · ~22 GB free for iOS 18.7.2 |
| **OS & GPU** | Android 11+ with a supported Vulkan GPU (CPU fallback available) |

## Getting Started

1. Download the latest **`PortalOS.apk`** from [Releases](https://github.com/sam140513/PortalOS/releases/latest) and install it.
2. Follow the first-launch device check and choose a system (default **iOS 27.2.1**).
3. Allow background/child processes when prompted (Phantom Process Killer disable via Developer Options / ADB).
4. Let PortalOS download and prepare the firmware directly from Apple's servers.
5. To install **iOS 18.7.2** side by side, open the **PortalOS Hub → iOS 18.7.2** tab and tap **Install Alongside** (or **Switch & Launch** if already prepared).

## Current Limitations

- **Face ID** is not possible on Android devices (requires TrueDepth IR + Secure Enclave hardware).
- **iOS 18.7.2 `.ipa` installer daemon:** the bundled `idroid-daemon` binary is currently compiled for iOS 27; full in-guest `.ipa` installation works on iOS 27.2.1.
- **iOS 18.7.2 background logs:** `bluetoothd` emits periodic `LeSecurityManager` keychain stackshots in the background (harmless to Lock Screen and SpringBoard).
- **First boot** of any freshly prepared system (or after clearing LaunchServices `.csstore` caches) takes 2–4 minutes while system apps register; subsequent boots are much faster.

## Documentation

| Document | Contents |
| --- | --- |
| [docs/architecture.md](docs/architecture.md) | System internals, Android app, host links, and repository map |
| [docs/building.md](docs/building.md) | Building `ikernel`, `fwprep`, GPU components, and the APK |
| [docs/development.md](docs/development.md) | Testing, `ikernel` flags, and debugging |
| [gpu/README.md](gpu/README.md) | Hardware rendering pipeline and benchmarks |
| [KNOWN-ISSUES.md](KNOWN-ISSUES.md) | Device/GPU compatibility and known bugs |
| [CONTRIBUTING.md](CONTRIBUTING.md) | Licensing rules, DCO sign-off, and clean-room policy |

## License & Legal

PortalOS is free software distributed under the **GNU General Public License v3.0 or later** ([LICENSE](LICENSE)). Each source file declares its license with an `SPDX-License-Identifier:` header.

- Graphics bridge components (`gpu/patches/`, `gpu/bundle/compat/`, and the bundled `reims-vgpu` / `metal2vulkan` libraries) are under `GPL-2.0-or-later OR LGPL-3.0-or-later`.
- `tools/fwprep/aea/` is under the MIT license ([LICENSE](tools/fwprep/aea/LICENSE)).
- This fork complies with upstream trademark rules ([TRADEMARKS.md](TRADEMARKS.md)) by using its own **PortalOS** name, Android package ID (`com.custom.myoslauncher`), and original geometric logo ([assets/portalos-logo.svg](assets/portalos-logo.svg)).

PortalOS is an independent project, not affiliated with or endorsed by Apple or Google. iOS, iPhone, iPad, iPadOS, Mac, macOS, Apple Watch, watchOS, Apple TV, tvOS, Apple Vision Pro, and visionOS are trademarks of Apple Inc. Android is a trademark of Google LLC.
