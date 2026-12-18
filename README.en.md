# BoxForever

[Русский](README.md) | [English](README.en.md) | [Español](README.es.md) | [Português (Brasil)](README.pt-BR.md)

> [!IMPORTANT]
> BoxForever development is temporarily paused while we overhaul the emulator core. Development will resume in January 2027. Thank you for your understanding.
>
> **BoxForever will be even better and easier to use!**

![BoxForever — original Xbox emulator for Android](assets/branding/BoxForever-README-EN.png)

BoxForever is an original Xbox emulator for Android. It requires an ARM64 device running Android 9 or later.

**[Download APK 3.2.4](https://github.com/Wannamingo/BoxForever/releases/download/boxforever-v3.2.4/BoxForever-3.2.4-release.apk)** · [Release, source and SHA-256](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.2.4) · [Release history](https://github.com/Wannamingo/BoxForever/releases)

[Official BoxForever website](https://boxforever.net/en/) · [Play over the internet](https://boxforever.net/en/#play-over-internet) · [Host for Windows](https://github.com/Wannamingo/BoxForever/releases/download/boxforever-v3.2.4/BoxForever-Host-Windows.exe)

## Support BoxForever

[![PayPal](https://img.shields.io/badge/PayPal-003087?style=for-the-badge&logo=paypal&logoColor=white)](https://paypal.me/BoxForever) [![GoDonate — contribute in RUB](https://img.shields.io/badge/GoDonate-RUB-FACC15?style=for-the-badge)](https://godonate.ru/@boxforever)

## What's new in BoxForever 3.2.4

- **Settings center.** Global and per-game settings share an adaptive layout, search opens the matching section, and each game shows its overrides.
- **Local networking.** System Link games on the same local network can be discovered automatically on the tested devices.
- **Xbox widescreen.** A new shortcut enables Xbox Widescreen and sets output aspect ratio to Auto. [#91](https://github.com/Wannamingo/BoxForever/issues/91)
- **Library.** The focus outline stays within the grid viewport, and selection follows the game during navigation and return. [#84](https://github.com/Wannamingo/BoxForever/issues/84)
- **FEX core.** Improved guest memory handling, XBE section loading, timers, and state restoration.

[Full release notes](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.2.4)

## Library views

### Pulse

<a href="docs/screenshots/3.2.3/pulse.png"><img src="docs/screenshots/3.2.3/pulse.png" alt="A four-column grid of Xbox game covers." width="760"></a>

| Showcase | Compact list |
| :---: | :---: |
| <a href="docs/screenshots/3.2.3/showcase.png"><img src="docs/screenshots/3.2.3/showcase.png" alt="A large Fable cover at left and a grid of other games at right." width="340"></a> | <a href="docs/screenshots/3.2.3/compact-list.png"><img src="docs/screenshots/3.2.3/compact-list.png" alt="Two columns of game titles, thumbnails, and genres." width="340"></a> |

| Edge-to-edge carousel | Perspective carousel |
| :---: | :---: |
| <a href="docs/screenshots/3.2.3/edge-to-edge-carousel.png"><img src="docs/screenshots/3.2.3/edge-to-edge-carousel.png" alt="The Beyond Good &amp; Evil cover centered in a row of game boxes." width="340"></a> | <a href="docs/screenshots/3.2.3/perspective-carousel.png"><img src="docs/screenshots/3.2.3/perspective-carousel.png" alt="Beyond Good &amp; Evil at left, with the other game boxes receding to the right." width="340"></a> |

| Arc | Filmstrip |
| :---: | :---: |
| <a href="docs/screenshots/3.2.3/arc.png"><img src="docs/screenshots/3.2.3/arc.png" alt="Game titles on an arc at left, the selected cover at right, and its description below." width="340"></a> | <a href="docs/screenshots/3.2.3/filmstrip.png"><img src="docs/screenshots/3.2.3/filmstrip.png" alt="A vertical row of covers at left and the Beyond Good &amp; Evil title and description at right." width="340"></a> |

## Game compatibility database

The catalog has 1,021 original Xbox game cards and 1,911 observations covering 759 games. Search by title or Title ID, switch between cards and a list, and filter by emulator, device, driver, or source. BoxForever, hakuX, and xbased reports are shown separately. Each report shows its emulator version and test conditions when available. A successful scene does not guarantee a full playthrough.

**Help expand the database by reporting both successful runs and problems.**

- **On the website** — open a game in the catalog and select “Add report”. Include the emulator version, device, result, and scene if available.
- **In the app** — select “Compatibility report” from the game card or pause menu, review the session summary, and confirm sending.

Reports are reviewed before publication. The app sends its session summary only after you confirm.

[Open the catalog and add a report](https://boxforever.net/games/#build=boxforever&lang=en)

## From BoxForever 3.1.9

- Experimental per-game Xbox refresh settings for 50 Hz and 60 Hz video modes.
- Assignable exit shortcuts, fullscreen library and settings, and frame intervals retained in reports exported while paused.
- Fixed the right black bar in Arctic Thunder and the green haze in the tested Psychonauts scenes.

[Full release notes](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.9#english)

## From BoxForever 3.1.8

- Fixed the first courtyard freeze in The Sands of Time and the lingering glow after the first Speed Kill in The Two Thrones.
- Arctic Thunder reaches the race. Fixed spectator rendering in Top Spin.
- Quick slots resolve open files on the current Xbox HDD. The pause menu keeps your single-line HUD setting.

[Full release notes](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.8#english)

## From BoxForever 3.1.7

- Tap selected touch buttons to hold them and again to release them. A macro can latch LT and RT together.
- Fixed NFS Carbon audio, Republic Commando startup, and Legacy of Kain: Defiance rendering. Both tested Akella editions of Prince of Persia now start.
- L1/R1 switch library groups. Export cached covers, customize pause actions, and add the HUD toggle to Quick settings.

[Full release notes](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.7#english)

## Features introduced in BoxForever 3.1.6

- The compact library bar is on by default. Search fills the available space. L1/R1 move toolbar focus, step through games and switch settings sections.
- BoxForever Host streams XISO games from your home PC through Tailscale. Find Host and SMB games under Net folder.
- Use touch and physical controller macros for simultaneous Xbox inputs such as X+Y. Choose 1×, 1.5× or 2× from the pause menu.
- The FPS limit applies to displayed frames independently of game timing. Fixed the white sky in the opening of Spider-Man 2.
- Remove all imported Slang presets in one action. Fixed overlapping shader settings rows.

[Full release notes](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.6#english)

## Features introduced in BoxForever 3.1.5

- Rewind to a checkpoint or hold an assigned gamepad button to fast-forward at 1.5× or 2×.
- OutRun 2006 race speed now follows fast-forward. Checkpoint recording preserves audio playback, and a stock Vulkan workaround reduces texture flicker on RG476H.
- The library adds larger carousel covers, a compact toolbar, cover download retry and optional haptics.
- Repeated Slang imports are deduplicated. Imported shaders and trainers can be removed individually.
- Pause with the on-screen button or your gamepad. Swipe to aim in the Shooter profile.

[Full 3.1.5 release notes](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.5#english)

## Features introduced in BoxForever 3.1.4

- Fixed an OutRun 2006 crash during startup videos by restoring write access across all guest mappings of a page.
- Restored dynamic shadows in Splinter Cell and fixed missing geometry on stock Mali-G57 Vulkan.
- Added an adjustable VHS effect and beta import of Slang presets from ZIP archives or folders in Display and picture → Shaders.
- Change order now scrolls with the other pause actions and can be moved like any other item.

[Full 3.1.4 release notes](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.4#english)

## Features introduced in BoxForever 3.1.1

- Move your saves and settings from 2.0.0. The migration wizard previews the backup, protects occupied slots and can save the current setup first.
- Library favorites, custom collections and a custom cover for any game.
- Compare local and cloud versions of slot 1 by date, device and preview. Restore a cloud copy to a free slot.
- Choose touch profiles on the game page or in pause. Halo 2 adds swipe aiming and fire while aiming. Burnout 3 adds racing controls with a wheel or arrows and optional gyroscope steering.
- Rendering fixes for Halo 2, Area 51, Republic Commando, Max Payne 2 and Midtown Madness 3, plus improved texture refresh and support for larger XBE section tables.
- Create a local problem report from a game page or pause, with the actual Vulkan driver, game settings and available performance data.

[Full 3.1.1 release notes](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.1#english)

## Features introduced in BoxForever 3.0.0

- **Cloud saves.** Sync slot 1 across devices with Google Drive or Yandex Disk. Choose a folder, create a subfolder and browse cloud saves by game, date and preview.
- **Game transfer.** Export Xbox progress, selected slots and per-game settings as one ZIP. Share slots through Android, and rename or protect manual slots.
- **Library and pause menu.** Search, launch and load saves while a scan is running. The first pause screen shows the main actions. Search in Settings can jump to individual controls.
- **Disc images and game options.** Run Xbox DVD CHDs from microSD, create Android shortcuts, install DLC, apply xdelta patches, attach HD texture packs and choose a 0.5×–4× render scale in 0.25× steps or 64/128 MiB of Xbox memory.
- **Compatibility.** Fixed the loading hang after the Ubisoft logo in *XIII*. Fixed large flashes and white gaps in foliage in tested scenes in *Psychonauts* on the stock Mali-G57 r40p0 driver.

[Full 3.0.0 release notes](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.0.0#english)

## Features introduced in BoxForever 2.0.0

- **CCI on microSD.** Open single-file and split images directly.
- **Video replay and magnifier.** Save replays as a 720p/30 MP4 with game audio. Hold Select + R3 to zoom in 2× and pan with the left stick.
- **Per-game settings.** Choose a Vulkan driver, set gyroscope steering or aiming, and calibrate the touch Light Gun.
- **Mods and offline cheats.** Choose which pack supplies a conflicting file, use 964 bundled ETM trainers, import XBTF trainers, or create your own rules.
- **Compatibility.** Fixed incomplete frames and cache corruption in *Kung Fu Chaos*, and distant building rendering in *Crazy Taxi 3* on Adreno 730 with Qualcomm 0615.60. *Forza Motorsport* 60/120 FPS mods support Title Update 0x301.
- **Experimental features.** An Insignia / Xbox Live setup wizard and the selectable Unified 0.5.15 G52 Index Arena driver. Insignia sign-in and online matches still need verification. Unified requires Android 12 or later.

[Full changes and validation results](releases/2.0.0.md#english)

## Installation

1. Download the signed APK. Version 3.1.8 uses package `io.github.wannamingo.boxforever`, so Android installs it separately from the public 2.0.0 release. Keep the previous installation until you have transferred and checked the game data you need. Upgrading a build with the same package ID retains app data.
2. Open the library and select the folder containing your ISO, XISO, CCI, CHD or CSO images. You can also launch games from folders containing `default.xbe`.
3. Choose a global driver in Settings or set a driver for an individual game in its settings. Options include System Vulkan, MaliSX2 0.6.1, Unified 0.5.1, experimental Unified 0.5.15, and ZIP import.

Video replay requires Android 10 and hardware H.264 encoding.

Download the two XML files, update ES-DE/custom_systems and fully restart ES-DE. Select BoxForever (Standalone) for Xbox. [ES-DE configuration for 3.1.3](https://github.com/Wannamingo/BoxForever/releases/download/boxforever-v3.1.3/BoxForever-3.1.3-ES-DE.zip)

## Compatibility

BoxForever supports the ANBERNIC RG477M (Mali-G615), RG476H (Mali-G57), RG Vita Pro, and RG Rotate (Mali-G52). Compatibility varies by game, device, and driver. [Tested games](docs/COMPATIBILITY.en.md) · [Game settings and data](docs/GAME_DETAILS.md)

## Building and sources

The 3.2.4 source is available under the `boxforever-v3.2.4` tag and as a ZIP on the release page. To build it, check out the repository with the FEX submodule and install the native dependencies listed in the build instructions. [Android build instructions](https://github.com/Wannamingo/BoxForever/blob/boxforever-v3.2.4/android/README.md)

## License and credits

hakuX is free software under **GPLv3 or later**: [COPYING](COPYING), [LICENSE](LICENSE), [licenses/](licenses/). Upstream: [rfandango/hakuX](https://github.com/rfandango/hakuX); its FEX fork and xemu-based APU retain their credits and licenses. This fork is not affiliated with Microsoft or ANBERNIC. Games, BIOS, HDD images, user data and private signing keys are not distributed.

## Project history

<details>
<summary>Earlier releases, benchmarks, and compatibility checks</summary>

## What's new in BoxForever 1.1.0

- Includes MaliSX2 0.6.1 and Unified 0.5.1. System Vulkan, both bundled drivers, and ZIP import appear on every device model.
- Hor+ widens recognized 3D scenes, keeps full-screen menus in proportion, and improves HUD placement.
- Fixed missing road and sky in Crazy Taxi 3 on Adreno 730 with the system Qualcomm 0615.60 driver.
- When an update removes the selected bundled driver, the app switches to System Vulkan. Imported ZIPs and selections of Unified 0.5.1 are preserved.

[BoxForever 1.1.0 release notes](releases/1.1.0.en.md).

## What's new in BoxForever 1.0.5

- Fixed rectangular shadow artifacts in Conker and added Unified 0.5.1 G52 Border Lab to the driver list.
- Added experimental Hor+ and 3:2, 16:10 and 21:9 display ratios.
- Shortened blocking presentation waits and added Vulkan diagnostics.

[BoxForever 1.0.5 release notes](releases/1.0.5.en.md).


## What's new in BoxForever 1.0.4

- Spanish and Brazilian Portuguese are available under **Settings → Application → Interface language**.
- **Settings → Application → Back up all settings** exports or restores one JSON file with the touchscreen layout, controller profiles, and global and per-game settings.
- Enable the eye button in the touchscreen editor and adjust its position, size, and opacity. All buttons support 0–100% opacity.
- Improved XISO directory lookup. Added occlusion query resets for Vulkan drivers without host query reset.
- The emulator applies the selected Xbox AV pack at launch and after loading a save state.
- On Vulkan device loss, the emulator cancels unfinished readbacks. After a transient presentation timeout, it retries the same frame.

[BoxForever 1.0.4 release notes and validation](releases/1.0.4.en.md).

## What's new in BoxForever 1.0.3

- The eye button at the top of the game hides and restores the on-screen controls, including **QS** and **QL**.
- Fixed a hang after Start in **Double S.T.E.A.L.: The Second Clash** by adding support for Xbox scatter reads.
- The APK uses the BoxForever release key and carries a signing lineage from the previous certificate. The app ID is preserved, and the updater supports Android-verified signing lineage.
- After upgrading from 1.0 on the Lenovo Legion Y700 (TB321FU), the existing library was available. **Crazy Taxi 3** restored its previous quick save with the system Adreno driver. The control toggle and pause menu were checked.

Play Protect blocked the APK during standard installation on the tested Y700. Gameplay checks followed the user's manual installation.

## What's new in BoxForever 1.0.1

- On-screen **QS** (quick save) and **QL** (quick load) use the current game's quick slot. They are hidden by default. In the pause menu, open **Edit on-screen controls**, tap QS or QL, then choose **Show**. You can move or resize either button and adjust its opacity.
- Turnip 26.0.0 R8 import and Vulkan loading were tested in Crazy Taxi 3 on the Lenovo Legion TB321FU and Huawei MNA-LX9. Quick-slot saving and loading were tested on Legion with the system Qualcomm driver and Turnip.
- On RG477M, Syberia was launched from ES-DE using both **BoxForever (Standalone)** and **HakuX-Mali (Standalone)**.

## New in 1.9

- Long-press a game card or press **Y / Menu** for game details, per-game settings, save slots, cover management, mods and cheats.
- Import mod ZIPs and cheats.txt files. Export or import Xbox UDATA and TDATA using a chosen folder.
- **Unified 0.4.64 AFBC** is selectable in GPU driver settings. [Game details guide](docs/GAME_DETAILS.md) · [Other Unified versions](https://github.com/Wannamingo/Unified/releases)

## New in 1.8

- Bundles **Unified 0.4.53** for ARM64 and Android 12+. Select it under **Settings → Graphics → GPU driver**. The same menu offers the system driver, earlier builds and ZIP import.
- **Restart** launches the game with current settings without returning to the library. The pause-menu header stays fixed while the actions scroll inside the panel.
- Internal resolution now changes in **0.5×** steps. Halo 2 fog and scope graphics have been fixed. Vulkan synchronization diagnostics now provide more detail.
- Unified 0.4.53 passed 156 rendering cases each on RG477M, RG476H and RG Rotate. A Need for Speed: Most Wanted race also loaded from a save state on all three.

## New in 1.7.1

- Selecting a game offers **Start a new game / Load latest save** in All games, recent games and search.
- Shows the latest state slot and date; loading is disabled when none exists. Existing saves are kept.
- Checked on RG477M, RG476H and Rotate, including real launches and state restores. Settings and driver choices were preserved.

[1.7.1 notes](releases/1.7.1.en.md) · [Screenshots](docs/screenshots/1.7.1/README.md) · [Validation](docs/VALIDATION-1.7.1.json).

## New in 1.7

- **Manual driver selection and ZIP import on every device**, without model or SoC restrictions. Detection only recommends; existing choices are retained.
- Bundled **Unified P77r1 testing release**. Official MaliSX2, M2+DS1 and P48r1 remain available.
- Selection, import and persistence after restart checked on RG477M, RG476H and Rotate; original settings and drivers restored.
- RU/EN package, ABI and driver-startup errors; safe paths and minimum Android API checks retained.

[1.7 changes](releases/1.7.en.md) · [Screenshots](docs/screenshots/1.7/README.md) · [Validation matrix](docs/VALIDATION-1.7.json).
P77r1 passed selected native/API checks; new gameplay FPS and long-session stability have not been measured.

## New in 1.6.1

- Automatic **Unisoc T820**, **Unisoc T618**, **Dimensity 8300 / 8300 Ultra** detection with manual driver selection in Settings.
- A chip-based catalogue without hiding drivers by Android version; actual library requirements are shown separately.
- T618 offers System driver and experimental Unified P48r1. Unified has not been tested on a physical T618.
- Updates retain the selected driver. Unified does not promise the highest FPS in every game.

[1.6.1 changes and limitations](releases/1.6.1.en.md), including the RG476H Dead or Alive Xtreme Beach Volleyball graphics and NFS Most Wanted speed reports.

## New in 1.6

- RG476H / Mali-G57 / Android 13 support and bundled Unified P48r1, qualified on RG476H and RG477M.
- An on-screen control editor with move, size, opacity, save and cancel; the existing button design is retained.
- Radial dead zones, Xbox square stick range, 50–150% reach and a visual controller test.
- Additional AMD FSR 1 upscaling, depth, frame output and GPU-resource lifetime fixes.
- xbased scheduler/file-I/O changes, network waits, timers, memory and XBE-loader improvements.
- Single-line HUD with SPEED based on Xbox virtual-time progress and an optional pace estimate against an explicit game-FPS reference.

[Detailed 1.6 notes](releases/1.6.en.md) · [Screenshots](docs/screenshots/1.6/README.md) · [Validation results](docs/VALIDATION-1.6.en.md). The final APK was checked with bundled Unified P48r1 on RG477M and RG476H. Previous RG Vita Pro and RG Rotate confirmations retain their original scope; the new features were not fully retested on those devices.

## New in 1.5

- Shaders: light/soft CRT, composite NTSC and temporal CRT; five mask styles with size, strength, scanline, glow, blur and curvature controls. Available from the library and pause menu with global and per-game settings. Off by default.
- Anisotropic filtering up to 16×, bounded by the selected driver.
- Separate movie aspect modes: automatic recognition, 4:3, 16:9 and manual switching.
- Experimental live internal resolution from 1× to 2× with measured probes and rollback; off by default.
- Bundled Unified M2+DS1 for RG477M on Android 14+, retaining official MaliSX2 0.2.3. Explicit existing driver selections survive updates.

Details, results and test scope: [release 1.5](releases/1.5.en.md). New features were checked on RG477M; Vita Pro and Rotate checks belong to the 1.4 line. Retained 1.4 features:

- Measured calibration: several configurations from one temporary checkpoint, actual FPS/P95, game-specific results and cancellation/crash recovery.
- Automatic settings that preserve manual values, plus a 30 FPS Economy preset.
- Game volume, mute, three audio-buffer choices and HRTF.
- Edge cropping, zoom, positioning and display refresh selection; retained 4:3 / 16:9.
- Optional normal-exit autosaves, resume prompts, a separate quick slot and Select + button shortcuts.
- Stick sensitivity/inversion, rumble strength, settings export/import.
- Temperature warnings and the retained single-row FPS/frametime/temperature HUD.
- Extended Syberia menu-background fix for imported shared RAM on Rotate.

A full 1.4 calibration cycle on RG477M measured about 60 FPS at 1× versus 48 at 2× in one Syberia scene. The 1.4 line reached Syberia gameplay on Rotate; the final APK passed Syberia menu checks and reached a Serious Sam level, around 60 FPS in captured frames. Vita Pro received 1.4 with verified data preservation before the Rotate extension; its Most Wanted benchmarks are from an earlier build: System 1× 30 FPS, System 2× 29.9 FPS. These checks are not one comparable cross-device benchmark.

[Calibration method](docs/MEASURED-CALIBRATION.en.md) · [RG477M results](docs/CALIBRATION-RG477M-1.4.en.md) · [Vita Pro benchmarks/temperatures](docs/RG-VITA-PRO-PERFORMANCE.en.md) · [1.4 gallery](docs/screenshots/1.4/README.md)

## Serious Sam and Russian voice audio

The T-Rus Ryudo folder package has a [launcher workaround](docs/SERIOUS-SAM.en.md): back up the original `default.xbe`, then copy `eng.xbe` as `default.xbe`. It reached gameplay on RG Rotate; **the owner confirmed preserved Russian voice audio**. Russian text was not separately verified. The emulator does not automatically rename game files.

## RG477M fixes

- MaliSX2 import/loading on RG477M, actual driver verification and explicit load errors.
- A bounded 64-fence completion queue and compatible presentation for drivers without timeline semaphores.
- Syberia and Ultimate Beach Soccer: fixed early exit from file-backed images by handling the in-memory XBE media flags.
- Serious Sam: guest SEH delivery and REP MOVS progress recovery fix the startup crash.
- Ultimate Spider-Man: PAGE_WRITECOMBINE attributes are preserved using the expanded upstream 1.2.0 memory fix, including MmSetAddressProtect and compatible MM v2 state fields.
- Serious Sam: unavailable/incomplete visibility queries no longer become false zero results, fixing black flicker and severe input delay.
- Warrior Within: linear video textures are matched by pitch, texel size and dimensions, fixing stripes and the stretched lower half of cutscenes.
- The Two Thrones: unaligned vertex arrays are repacked without changing attribute values, fixing excess character geometry and triangles.
- The Sands of Time: exact bloom texture bounds remove the green right edge while retaining the effect.
- The Sands of Time / MaliSX2 0.2.3: splitting legacy render passes at blend/write-mask transitions and synchronizing attachments remove flickering black sky/floor blocks.
- FPS limits: unlimited, 30, 60, 90 or 120. The tested console retains 120 FPS; the limiter avoids a frame backlog and preserves a game’s own lower cap.
- The release HUD has one row for FPS, average/last frame time and available CPU/GPU/battery temperatures. Lower diagnostic rows and temporary experimental modes are absent.
- The supplied artwork is used for legacy, adaptive and monochrome icons across five densities, preserving its aspect ratio.
- Updated to hakuX 1.2.0, retaining upstream audio, memory, thread-stack, controller and System Link changes. present_cpu_wait and rop_pass_split have distinct bits; fpslimit uses the shared parser, and the adrenotools hooks are built together.

See the complete [release notes](releases/1.5.en.md) and [technical details](android/RG477M.md).

## Successfully launched games on RG477M

**RG477M: the owner confirmed all 74 game folders working on 2026-11-02**, on the 1.6-test/code25 validation line. This includes variants, rather than 74 unique titles, and does not establish full playthroughs. [Current list and validation scope](docs/COMPATIBILITY.en.md). The earlier image list below is retained as history; it does not replace the newer folder check.

- Call of Cthulhu: Dark Corners of the Earth — the owner confirmed gameplay and the corrected introductory cinematic on RG477M.
- Colin McRae Rally 2005
- Dead or Alive Xtreme Beach Volleyball
- Jet Set Radio Future
- Manhunt
- Midnight Club 3: DUB Edition
- Need for Speed: Carbon
- Need for Speed: Hot Pursuit 2
- Need for Speed: Most Wanted – Black Edition
- Need for Speed: Underground 2
- OutRun 2006: Coast 2 Coast
- Pinball Hall of Fame: The Gottlieb Collection
- Prince of Persia: The Sands of Time
- Prince of Persia: The Two Thrones
- Prince of Persia: Warrior Within
- Pro Evolution Soccer 5
- Pro Tennis WTA Tour (Europe)
- Rayman 3: Hoodlum Havoc
- Serious Sam
- Serious Sam II
- Soulcalibur II
- Spyro: A Hero’s Tail
- SSX on Tour
- Street Racing Syndicate (SRS)
- Syberia
- Tennis Masters Series 2003
- Ultimate Beach Soccer
- Ultimate Pro Pinball
- Ultimate Spider-Man
- WTA Tour Tennis (USA)
- XGRA: Extreme G Racing Association

## Known limits

Checked on 2026-10-30: **Manhunt** starts directly from a folder with 969 files and reaches gameplay at approximately **50 FPS** in the PAL version. No full playthrough was performed.

Every Ultimate Spider-Man comic scene and long gameplay sessions have not been checked. Conker: Live & Reloaded is absent from the current confirmed 74-folder list; no full playthrough was checked. Dimensity 8300/8300 Ultra is recognized through MT6897 identifiers, but actual hardware testing was on RG477M.

</details>
