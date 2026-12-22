<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="128" height="128" alt="Winlator Mali Lite icon" />
</p>

# Winlator Mali Lite

[Español](README.es.md)

**A fork made to measure for budget phones** of [Winlator Mali](https://github.com/GunaCharanTeja/WinlatorMali) by GunaCharanTeja (Fcharan), which does all the hard work. Winlator Mali is built on [Winlator](https://github.com/brunodev85/winlator) by brunodev85 and Winlator Bionic by Pipetto Cripto. Thank you all.

Winlator Mali runs Windows games on Android phones with Mali GPUs (MediaTek, Exynos, Tensor) and also works with Adreno. This fork keeps all of that, fixes two problems we hit while playing with a controller and adds a few things for slower phones: a DXVK tuned for Mali, an "FPS only" HUD and, on rooted phones, speed limits per game.

## What this fork changes

- **Winlator no longer takes over USB devices.** Winlator Mali claimed USB controllers to make them vibrate, cutting them off from Android. A controller the phone already drove (an Xbox Series pad on a POCO X6 Pro) stopped reaching the game and the permission dialog kept coming back, and on a Tecno Pova 5 it picked a device that is not a controller and froze the whole phone asking for it. Now controllers reach the game through Android, as they do in every other app. Vibration through USB is the only thing given up.
- **Holding a controller button no longer stalls the game.** A button the game had used was reported to Android as unhandled, so Android turned a held B into Back on every repeat, 20 times a second. On HyperOS each one froze the screen for 84 to 141 ms. Now the game keeps the button.
- **Its own app and icon.** It installs as `dev.cleyvin.winlator`, next to the original Winlator Mali, and each app keeps its own containers.
- **A DXVK made for Mali GPUs.** The `1.10.3-mali` DXVK version changes only the 32-bit Direct3D 9 library: it overlaps render passes, breaks them less often and remembers occlusion answers. Old Direct3D 9 games (Unreal Engine 3 above all) run faster on Mali; it adds no frame rate limit. Source and details in [`dxvk-mali/`](dxvk-mali/).
- **New containers do x87 maths the fast way.** Their "FEXCore Preset" starts at "Intermediate + fast x87", which works out the old x87 floating point of 32-bit games in 64 bits instead of 80. On a Tecno Pova 5 (Helio G99), Brothers: A Tale of Two Sons went from about 18 to 22–28 fps and Need for Speed: Most Wanted (2005) from 21–23 to 36 fps. Most Wanted was measured at 320×200 with the car standing at the start line. Measured again later, racing at 854×480, it gave 37 to 38 fps with the new preset. The preset makes these games faster, not freeze-proof: Brothers still froze once with it under Proton 9.0. Containers you already have keep their preset: choose "Intermediate + fast x87" in the container's settings to switch. If a game then shows wrong physics or geometry, go back to "Intermediate".
- **"FPS only" in the HUD.** One button in the in-game HUD settings leaves only the frame rate on screen, small, so you can see how a game runs without covering it.
- **Root-only tuning per container.** On rooted phones, a container's Advanced tab gets a "Root only" section: a top speed for each group of CPU cores, a lowest GPU speed and the uclamp boost, listing only the speeds the phone reports. They apply while that game is in front and are undone when you leave it. Lowering the CPU top speed can keep a hot phone from throttling hard. Without root the section is hidden; the non-root options under Settings stay as they were.
- **Errors say what went wrong.** When something fails, the app says what, with the exact error, instead of failing in silence: installing the system files (the file and the system's error, and how much space is free), creating a container (which Wine prefix it tried and why each one failed), installing contents, a DXVK, VKD3D, driver or Box64 version that could not be extracted (said when the game starts, and tried again next time), and the root tuning (su refused, a value the kernel would not take, values that could not be put back). A game that closes before showing anything, cannot start or crashes leaves a message on the next start with Wine's exit code and its last output lines; if nothing has appeared after 60 seconds, the app says whether Wine is still running.
- **A session ends when its game does, also under Proton 10.** Proton 10 kept its desktop open after the game had quit, a black screen you could only leave from the menu. The app now closes it once no program is left, and stays out of the way while a launcher hands over to its game.

## Install

1. Download `WinlatorMali-Lite.apk` from the [latest release](https://github.com/iCleyvin/WinlatorMali-Lite/releases/latest) and install it. If Google Play Protect says the app was made for an older version of Android, tap **More details** and then **Install anyway**: Winlator targets that version on purpose, because it needs it to run Wine, and the original does the same.
2. Open it. The first time it sets up its Windows system, which takes a few minutes.
3. Create a container and add your game, as in Winlator Mali.

Every update is signed with the same key, so it installs over the previous one and keeps your containers.

## Requirements

| | |
|---|---|
| Android | 8.0 or newer, 64-bit (arm64) |
| GPU | Vulkan; made for Mali, also works on Adreno |
| Space | About 2 GB for the app and its system, plus your games |

## Tested phones

| Phone | GPU | Game | Result |
|---|---|---|---|
| POCO X6 Pro 5G | Mali-G615 MC6 | Need for Speed: Most Wanted (2005), maximum detail, 1600×720 | 66 to 76 fps racing. Worst frame down from 141 ms to 58 to 66 ms with the button fix |
| Tecno Pova 5 | Mali-G57 MC2 | Brothers: A Tale of Two Sons, original graphics, 854×480 | 31.8 fps while cool (the game's own limit), 25.6 to 26.1 once the phone slows down to cool |

These figures come from the same two fixes applied to Winlator Mali 1.2.1. Brothers also needed a few container settings to start.

Tried it on another phone? [Open an issue](https://github.com/iCleyvin/WinlatorMali-Lite/issues/new) with the phone, the game and how it ran.

## Build

Like Winlator Mali: `./gradlew assembleStandardRelease` with Android SDK 35, NDK 29.0.14206865 and the `adrenotools` submodule (`git submodule update --init`). The build downloads `imagefs.tzst` from Winlator Mali's own releases.

## License

MIT, like Winlator and Winlator Mali (see [LICENSE](LICENSE)). The bundled components keep their own licenses, which are listed in the app under About.
