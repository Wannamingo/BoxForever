# Changelog

## BoxForever 4.0.0

Adds automatic display refresh selection and frame pacing for recognized Bink videos, per-game subtitle translation, experimental English speech recognition, game audio gain, an adaptive menu button, an in-app JMP patch catalog, per-game controller shortcuts, adjustable frame caps, new HUD modes and quick-save recovery. Improves FEX memory handling, Vulkan presentation, cache restoration, pause controls and room voice. Fixes settings backup export after choosing a launch mode.

[Release notes in Russian and English](releases/4.0.0.md)

## BoxForever 3.2.6

Adds a unified multiplayer hub, friends and profile recovery, per-game keyboard and touch controls, regional mods and XBE patch imports, a 45 FPS cap, a configurable HUD and built-in VHS audio for fast-forward.

[Release notes in Russian and English](releases/3.2.6.md)

## BoxForever 3.2.4

Adds an adaptive settings center and a shortcut for Xbox widescreen. Improves library focus, automatic System Link discovery on LAN, and FEX guest memory and timer handling.

[Release notes in Russian and English](releases/3.2.4.md)

## BoxForever 3.2.2

- Refined library focus, scrolling, trigger repeat, and launch covers. Returning from a game restores search and selection.
- Added per-game Xbox memory and read timing controls.
- Added voluntary compatibility reports from the game card and pause menu, with automatic retry when connectivity returns.
- Fixed Marvel vs. Capcom 2 USA rev. 2 startup (#77) and a Colin McRae Rally 3 racing crash (#80).

[Release notes in Russian and English](releases/3.2.2.md)

## BoxForever 3.2.1

Restores Psychonauts Buka intro movies and Jade Empire Focus Mode rendering.
Fixes loading in Morrowind GOTY and True Crime: New York City. Reserves NV2A
memory correctly with expanded Xbox RAM and defaults The Sands of Time to
128 MiB. Adds per-game controller profiles, quick access to game settings,
persistent cover art, proportional screen fill, and Vulkan diagnostics.

[Release notes in Russian and English](releases/3.2.1.md)

## BoxForever 3.2.0

Improves controller navigation and resume options in the library. Adds per-game
cloud save sync with conflict copies, direct xemu disk and snapshot import,
individual screenshot and clip deletion, and combined Slang and built-in VHS.
Improves frame pacing and fixes game-specific issues in Serious Sam, Conflict,
Tomb Raider: Legend, Project Gotham Racing, Riddick and The Sands of Time.

[Release notes in Russian and English](releases/3.2.0.md)

## BoxForever 3.1.9

Adds experimental per-game Xbox refresh settings, assignable exit shortcuts
and fullscreen mode for the library and settings. Problem reports retain
frame intervals across pause. Fixes Arctic Thunder's right black bar and
the green haze in the tested Psychonauts scenes.

[Release notes in Russian and English](releases/3.1.9.md)

## BoxForever 3.1.8

Fixes the first-courtyard freeze in The Sands of Time, lingering Speed Kill
glow in The Two Thrones, named events in Arctic Thunder and spectator
rendering in Top Spin. Restores open files in transferred quick slots,
persists the pause-menu HUD toggle and improves frame pacing diagnostics.

[Release notes in Russian and English](releases/3.1.8.md)

## BoxForever 3.1.5

Adds gameplay rewind and hold-to-fast-forward at 1.5× or 2×. Fixes the race clock
and texture flicker in OutRun 2006, updates the library and cover download
controls, and adds selective removal of imported Slang presets and trainers.

[Release notes in Russian and English](releases/3.1.5.md)

## BoxForever 3.1.4

Fixes an OutRun 2006 startup video crash and restores dynamic shadows and parking
garage geometry in Splinter Cell. Adds a configurable VHS effect and beta import
of libretro Slang presets. Change order now scrolls with the other pause actions.

[Release notes in Russian and English](releases/3.1.4.md)

## BoxForever 3.1.3

Adds pause menu reordering, an optional game launch dialog, IPS and BPS patches,
and beta XISO streaming from a home SMB share. Updates the ES-DE profile and
fixes rendering and loading issues in The Sims and Return of the King.

[Release notes in Russian and English](releases/3.1.3.md)

## BoxForever 3.1.2

Adds a selectable Racing touch layout and per-game button remapping. Reorganizes
settings, adds pinned pause controls, and improves the renderer on several games.

[Release notes in Russian and English](releases/3.1.2.md)

## BoxForever 3.1.1

[Release notes in Russian and English](releases/3.1.1.md)

## BoxForever 3.1.0

Adds direct Xbox CSO playback, two game box carousels, a title wheel, automatic
cover downloads, optional recent games, and video replays up to three minutes.
Improves the pause menu and portrait library header, adds Hor+ 20:9, and fixes
the Crazy Taxi 3 timer spacing in widescreen.

[Release notes in Russian and English](releases/3.1.0.md)

## BoxForever 3.0.0

Adds cross-device save-state sync through Google Drive and Yandex Disk, slot
sharing, and a one-time update summary. Fixes XIII hanging after the Ubisoft
logo and includes the Psychonauts renderer fixes and library changes from 2.1.0.

[Release notes in Russian and English](releases/3.0.0.md)

## BoxForever 2.1.0

Keeps the library usable while scanning, adds a shorter pause menu and a Basics
screen, expands per-game settings and action search, and adds protected save slots,
on-frame picture previews, and per-game media. Includes Psychonauts graphics fixes.

[Release notes in Russian and English](releases/2.1.0.md)

## BoxForever 2.0.0

Adds CCI, video replay, an in-game magnifier, mod conflict selection, per-game drivers,
gyroscope controls, touch Light Gun and offline cheats. Includes game compatibility
fixes, experimental Insignia support and a selectable Unified 0.5.15 G52 driver.

[Release notes in Russian and English](releases/2.0.0.md)

## BoxForever 1.1.0

- Bundle MaliSX2 0.6.1 and Unified 0.5.1. List both drivers, System Vulkan, and ZIP import on every model.
- Switch to System Vulkan when the selected bundled driver has been removed.
- Improve Hor+ HUD placement and present frames in their original proportions when no suitable 3D view is detected.
- Re-emit dynamic Vulkan state after pipeline binds on Adreno 730 with Qualcomm driver 0615.60. Verified in Crazy Taxi 3 on Huawei.
- [Русский](releases/1.1.0.ru.md) · [English](releases/1.1.0.en.md) · [Español](releases/1.1.0.es.md) · [Português (Brasil)](releases/1.1.0.pt-BR.md)

## BoxForever 1.0.5 — 2026-11-26

- Preserve white borders when rendering Conker's RGB565 shadow textures without formatless custom Vulkan border colors.
- Bundle Unified 0.5.1 G52 Border Lab as a selectable driver.
- Add experimental Hor+ and 3:2, 16:10 and 21:9 display ratios with HUD corrections.
- Shorten blocking waits in the Vulkan presentation thread and retain pending frames across retries.
- [Русский](releases/1.0.5.ru.md) · [English](releases/1.0.5.en.md)


## BoxForever 1.0.4 — 2026-11-25

- Added Spanish and Brazilian Portuguese interface translations. Select either language under Settings → Application → Interface language.
- Export and restore portable settings as one JSON file, including the touchscreen layout and per-game settings.
- Enable and customize the eye button in the touchscreen controls editor. Controls support 0–100% opacity.
- Improved XISO directory traversal so the emulator can find files in deep directory indexes and stop cleanly if an index loops.
- Added a Vulkan command-buffer reset path for occlusion queries on drivers without host query reset.
- Synchronized the guest Xbox video pack at game launch and after loading an emulator save state.
- Cancelled unfinished GPU readbacks on Vulkan device loss, woke blocked waiters, and retried presentation after transient timeouts.
- [Русский](releases/1.0.4.ru.md) · [English](releases/1.0.4.en.md)

## BoxForever 1.0.3 — 2026-11-24

- Added an in-game button to hide or restore on-screen controls, including quick save and quick load.
- Fixed the hang after Start in Double S.T.E.A.L.: The Second Clash by implementing Xbox scatter reads.
- Moved to the BoxForever release signing key and taught the updater to accept a verified signing lineage.
- Checked an upgrade from 1.0 and quick-save restoration in Crazy Taxi 3 on Lenovo Legion Y700 after the user's manual installation. Play Protect blocked the standard installation on that device.

## HakuX-Mali 1.8 — 2026-11-14

- Bundled Unified 0.4.53 with Android 12+ support and fixes for non-power-of-two vertex attribute divisors.
- Added in-game restart to apply graphics settings without going back to the library. Fixed scrolling in the pause panel.
- Added half-step internal resolution. Fixed Halo 2 fog and scope graphics, improved Vulkan timeline diagnostics, and ported HakuX-Advanced rendering and update fixes.
- [Русский](releases/1.8.ru.md) · [English](releases/1.8.en.md)

## HakuX-Mali 1.0 — 2026-10-30

- Artwork update (Android build 15): supplied HX launcher icon and GitHub banner, including both language pages. Corresponding sources: `v1.0-branding.1`.

- Renamed the app and fork to HakuX-Mali; version 1.0, Android versionCode 14.
- Direct launch from Xbox game folders containing default.xbe, with library metadata and frontend path support.
- Retained image support, RG477M fixes, experimental RG VITA Pro support, bundled MaliSX2, supplied icon, 120 FPS limit and single-line temperature HUD.
- Updated the fork release feed and bilingual documentation.
- [Русский](releases/1.0.ru.md) · [English](releases/1.0.en.md).

## v1.2.0

System link, stability and compatibility improvements.

### Network
- **System link over your network** — Settings → Network → System link → LAN: hakuX devices on the same Wi-Fi network find each other as Xbox consoles on a LAN do. Devices the network's broadcasts don't reach, on another subnet or a VPN such as ZeroTier or Tailscale, are added by address under Other consoles
- **XLink Kai** — system link over the Internet through an XLink Kai engine running on a computer on your network; its web page picks the game's arena
- **Console identity** — each console has its own serial number, network address and online key. A device whose hard disk was copied from another one offers to make itself a new identity, since two consoles with one identity can't see each other


### Games
- **Sega GT 2002** — the cars have their paint, reflections and sun highlights
- **Doom 3** — no longer crashes as its main menu loads
- **Fatal Frame II** — starts and reads its disc in the order it asks for
- **AirForce Delta Storm** — answers the controller and the on-screen controls (it ignored all input)
- **Silent Hill 2** — no longer crashes when it loads a room
- **Splinter Cell: Double Agent** — no longer closes on boot
- **Super Monkey Ball Deluxe** — its title movie plays and its movies aren't black
- **Ultimate Spider-Man** — no longer crashes a second into boot
- **Grand Theft Auto III** — no longer shows its bad-disc screen
- **Project Gotham Racing 2** — the attract replay no longer goes black
- **Dungeons & Dragons Heroes** — the tutorial's prompts show
- **Sound** — games that hold their voices while the sound engine updates them, or stop a voice as it changes, no longer freeze or play a stopped voice on

### Performance
- **Fewer stutters with Turnip** — frames reach the screen without a CPU wait in front of each one

### App
- **Controllers** — only the players with a controller are plugged into the console (player 1 always, for the on-screen controls), and a controller plugs in or out as it connects, disconnects or is assigned to another player, without restarting the game

## v1.1.0

GPUs beyond Adreno (experimental).

### GPUs
- **Mali, Xclipse and PowerVR (experimental)** — hakuX runs on GPUs other than Adreno: features they lack are replaced (BC and 4444 textures decoded up front, standard border colours, the push block in a buffer, D32S8 depth), and known driver bugs are worked around (`hw/xbox/hle/vk/quirks.c`). Burnout 3 and Mercenaries run cleanly on a Pixel 8 (Mali-G715)
- **Vulkan 1.1 drivers** — GPUs whose drivers stop at Vulkan 1.1 (Valhall Mali on older or vendor-capped drivers, Qualcomm's own older drivers, early Xclipse, PowerVR BXM) run through a compatibility layer (`hw/xbox/hle/vk/compat.c`)
- **Older GPUs without descriptor indexing (experimental)** — Bifrost Mali (G71, G72, G76, G52) and PowerVR Rogue: each draw binds its own textures, and depth is clamped in the shader where the GPU can't
- **Adreno** — unchanged: every replacement is off where the GPU has the feature.

### App
- **GPU driver** — a screen of its own (Settings → GPU driver): the system driver and the stored packages in one list, with their versions and authors. Packages are checked when added and can be deleted (deleting the one in use goes back to the system driver)
- **Turnip recommended** — a Qualcomm phone running its own driver older than Vulkan 1.3 suggests a Turnip driver once, from the library
- **Back key** — the device's back key opens the in-game menu, from any input, including the Retroid Pocket 5's own Back. A controller with both Back and Select keeps Back for the menu; on one without a Select key, Back is the Xbox Back button
- **Dark theme** — Settings → Display → App theme: the phone's, light or dark; the in-game menus follow it, in the app's green rather than Android's teal
- **Controller navigation** — the app works with a controller: the focused item stands out (a game is outlined in green), A selects, B goes back, and Y or Select opens a game's menu. The search field opens the keyboard only on A, the library has a refresh button, the mapping sliders move with left and right, release notes scroll, and X deletes a savestate from the in-game Load state list


## v1.0.0

A new core replaces xemu's QEMU-based one.

### New core
- **CPU** — the Xbox's x86 code runs on a FEX JIT (FEXCore fork), and the Xbox kernel is reimplemented natively (`native/kernel`): no QEMU
- **GPU** — the NV2A push buffer is decoded into Vulkan (HLE, `hw/xbox/hle`). Custom drivers (Turnip) load through adrenotools; driver-specific workarounds are quirks (`hw/xbox/hle/vk/quirks.c`, `debug.hakux.quirks`)
- **Audio** — the MCPX APU runs on the core's own services (`native/dev/apu`), out through AAudio
- **Savestates** — per game, in slots, with the hard disk's files
- **Mods and cheats** — per game, from `mods/` (library long-press "Mods & cheats"): XBE patches and replaced disc files; 60 and 120 fps mods for 13 games (`mods/README.md`, generators in `tools/mods`)
- **Controllers** — each physical controller routed to a player with its own mapping; the on-screen controller adds to player 1

### New features
- **Updates** — hakuX looks for a newer release on GitHub when it starts and on demand (Settings → Updates); one found shows its notes and installs from there
- **Frontends** — a game launched from ES-DE or another frontend returns to it when it closes
- **Console clock** — follows the phone's time and time zone, or a time set by hand (Settings → Console → Clock)
- **Start errors** — a game that can't start says why (the file can't be read, isn't an Xbox disc, or its program can't load) and goes back to the library
- **Mods** — Halo 2's 60 fps mod draws characters, vehicles and objects at 60; DOA2's 120 fps mod keeps the select screen's legend

### Performance
- **No pipeline-cache stutter** — each game keeps its own pipeline cache, written only after new compiles; the one shared by every game was rewritten every few seconds and froze the picture for 0.2–0.8 s (Ninja Gaiden Black)
- **Audio** — about 32 ms of latency instead of 128 ms, and less CPU for the sound engine
- **GPU emulation** — faster push-buffer decoding, texture unswizzling (NEON) and hashing, fewer lookups per draw
- **Savestates** — compressed on several threads (a Halo 2 save: 9.6 s to 3.9 s)
- **Idle frames** — the screen isn't redrawn when nothing changed, and the on-screen controller redraws only what changed
- **Disc reads** — a large read waits only its own thread, not the whole game
- **Library** — folders scanned in one pass (38 games: 270 ms to 63 ms)

### App
- **On-screen controller** — the menu button is a green dot
- **Large screens** — Android 16 keeps the landscape lock (the app is declared a game)
- **Storage** — JIT symbol maps left by earlier builds (gigabytes on some devices) are deleted at start
- **Backups** — hakuX's data is left out of Android's cloud backups and device transfers
- **Library** — savestate thumbnails and driver ZIPs load off the main thread

## v0.3.1

### New Features
- **Persistent log capture** — logs kept per session, rotated

### Improvements
- **Texture decompression** — S3TC decoded on several threads; 3D textures no longer use native BC (it corrupted BC3)
- **Surface eviction** — lazy, without a GPU finish per eviction, and no download for VRAM data that is never read
- **Texture cache** — no thrashing from an aggressive memory budget trim
- **Profiling** — all instrumentation behind `NV2A_PERF_LOG` (off by default)
- **XISO conversion** — extract-xiso replaces the Rust xdvdfs converter (no Rust/Cargo dependency)

## v0.3.0

### New Features
- **Per-game settings** — overrides per game in the settings UI
- **Xbox dashboard** — dashboard management, HDD tools, Insignia networking (NAT)
- **Texture dump and replacement**
- **Game compatibility quirks** — a per-game layer (Fable's cycle-breaker)
- **Debug log export** — from the settings
- **Skip boot animation** toggle

### Improvements
- **Vulkan** — native BC texture upload when the GPU has it, batched render sync, NEON blits, descriptor management without bindless textures
- **Vertex shaders** — the emulator stub replaced; uniform uploads optimized
- **Audio** — aligned with x1_box
- **Emulator process** — runs separately again (`:xemu`)
- **XISO** — the original ISO kept after conversion

### Bug Fixes
- Surface eviction VRAM corruption and stale texture sampling
- Vulkan pipeline exhaustion and eviction crashes
- A crash on a quick emulation restart (RCU)
- The 30 fps trap
- XISO conversion launching the original file when SAF renamed the output

## v0.2.1

### Bug Fixes
- **Fix HDD corruption** — restore block device flush on app terminate and background to persist QCOW2 metadata. Cache partition clear now uses synchronous writes
- **Fix game freeze on TB flush** — disable post-flush rewarm on Android which could hang on self-modified code
- **Fix TB cache prewarm crash** — disable startup prewarm on Android. Add build hash to tb_cache.bin for auto-invalidation on new builds
- **Fix on-screen controller hidden on some devices** — filter out virtual/internal devices (accelerometers, gyroscopes) that falsely report as gamepads

### Improvements
- **Simplified FPS overlay** — shows only FPS count
- **Unified log tags** — all logcat output uses hakuX prefix. Filter with: `adb logcat | grep hakuX`
- **HDD cache clear on background thread** — prevents ANR on large images

## v0.2.0

### New Features
- **OpenGL ES renderer** — experimental alternative to Vulkan, selectable in Graphics settings
- **EEPROM editor** — change Xbox language, video standard, resolution modes, aspect ratio, refresh rate
- **Settings index** — reorganized into 4 sections: hakuX Data, Graphics, Debug, EEPROM
- **System file pickers** — change MCPX ROM, Flash ROM, HDD image from settings
- **HDD export** — save a copy of the Xbox HDD to any folder
- **Games folder in settings** — moved from library screen to settings
- **Game search** — search bar with live filtering in game library
- **Pull-to-refresh** — swipe down to rescan games folder
- **XISO progress bar** — real progress tracking across copy/convert/save phases
- **XISO integrity check** — verifies XISO before launch, auto-rebuilds from ISO if corrupt

### Improvements
- **Controller overlay** — D-pad/stick repositioned, LS/RS as separate buttons, menu button, swipe-up gesture, trigger axis fix (-1.0 for release), per-pointer tracking
- **Pause menu** — actually pauses emulation, simplified UI
- **NEON optimizations** — S3TC decompression and texture swizzle (benefits both renderers)
- **XISO conversion** — staged in temp directory, clean up on interruption, write permission check
- **FPS overlay** — shows driver info or "OpenGL ES" label, frame pacing, shader stats
- **Clear code cache** button in Debug settings
- **Graceful VK texture LRU handling** — skip instead of crash when cache exhausted

### Bug Fixes
- Fix TB cache crash when FP settings change between sessions
- Fix pause/resume not working from in-game menu
- Fix GLES geometry shader crash (gl_PointSize unavailable without extension)
- Fix GLES shader version detection (was hardcoded to 320, now auto-detected)
- Fix shader link failure crash (graceful fallback instead of assert)
- Fix shared GLSL changes breaking VK (gated behind renderer check)

### Rebranding
- Package renamed to `com.rfandango.haku_x`
- Debug builds install alongside release (`com.rfandango.haku_x.debug`)

## v0.1.0

- Initial release
