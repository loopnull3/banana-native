# Banana 3DS: Azahar with a USB second screen

Banana 3DS is the [Azahar](https://github.com/azahar-emu/azahar) 3DS emulator with one addition: a second Android device on a USB cable becomes the bottom
screen. The phone shows the top screen, the second device (a tablet, another phone) shows the bottom screen as large as its display allows at the 3DS's 4:3
shape, and touching it is the 3DS touch screen. Unplug the cable and both screens come back to the phone, laid out as the settings say.

There are two apps, both built here from source:

| App | Package | Install on | What it is |
|---|---|---|---|
| Banana 3DS (`banana-3ds.apk`) | `dev.nxnative.azahar` | the phone that runs the games | Azahar at [`AZAHAR_COMMIT`](AZAHAR_COMMIT) with [`patches/`](patches) and [`overlay/`](overlay); its own package, so it installs beside Azahar |
| Banana Screen (`banana-screen.apk`) | `dev.nxnative.screen` | the second device | a small app (Android 7 or later) that shows the picture and sends touches back |

The Banana Native launcher's home screen has a 3DS button that opens Banana 3DS, or says how to get it (`ThreeDs.java`). Banana 3DS plays the games the person
dumped from their own 3DS; it is set up as Azahar is, and nothing here asks for keys or games.

## Use

1. Install `banana-3ds.apk` on the phone and `banana-screen.apk` on the second device (from the latest `azahar-build-*` release, or build them: below).
2. Connect the two with a USB-C cable (a data cable, not a charge-only one). Android on one of them asks to open Banana 3DS or Banana Screen for the other device:
   allow it, and tick "always" so it does not ask again. A second question follows once the other device has switched (it comes back as an "Android Accessory").
3. Start a game in Banana 3DS. The bottom screen moves to the second device within a second or two; the phone keeps the top screen.

Either device can be the USB host; whichever Android picked starts the link. The host powers the other one, so with the tablet as host it charges the phone.
To swap, open the USB notification on either device ("USB controlled by").
If nothing happens, open Banana Screen on the second device, or start the game again: each app looks for the other when it starts.
Leaving Banana Screen (Home, or the screen turning off) hands the bottom screen back to the phone until it is opened again.

## How it works

| Part | Where |
|---|---|
| Link: Android Open Accessory. The USB host asks the other device to become its accessory, naming the other app (`Aoa.MODEL_SCREEN` / `MODEL_SOURCE`), then both read and write the accessory's bulk endpoints (`HostLink` / `AccessoryLink`) | [`overlay/src/android/screenlink/common`](overlay/src/android/screenlink/common/java/dev/nxnative/screenlink) |
| Wire format: 8-byte headers, `HELLO` both ways with the screen's size, `VIDEO_CONFIG` / `VIDEO` / `STOP` to the screen, `TOUCH` / `KEYFRAME` back, `BYE` when a side goes away; transfers of at most 16 KiB, each message ending on a short packet (`Wire.java`; tested on the JVM by [`tests/WireJvmTest.java`](tests/WireJvmTest.java) through `dm/tools/tests/test_azahar_wire.py`) | same |
| Picture: Azahar's secondary display (a `Presentation` with its own surface, `SecondaryDisplay.kt`) goes to a private virtual display whose surface is an H.264 encoder's input (`ScreenSource.java`): 4:3, at most 1280x960 (4x the 3DS's bottom screen), about 12 Mbit/s, no B-frames, real-time priority | [`overlay/src/android/screenlink/source`](overlay/src/android/screenlink/source/java/dev/nxnative/screenlink/ScreenSource.java), [`UsbScreen.kt`](overlay/src/android/app/src/main/java/org/citra/citra_emu/display/UsbScreen.kt) |
| Layout: while linked, the phone's window shows the top screen only and the secondary display the bottom one, whatever the layout settings say; the settings are not changed (`Layout::SetAndroidLinkedSecondary`, `NativeLibrary.setScreenLinked`) | [`patches/0001-screen-link.patch`](patches/0001-screen-link.patch) |
| Screen app: a low-latency hardware decoder into a 4:3 view fitted to the display, frames shown as soon as they are decoded; after a dropped frame it waits for a key frame and asks for one | [`overlay/src/android/screen`](overlay/src/android/screen/src/main/java/dev/nxnative/screen/ScreenActivity.java) |

USB 2.0 carries the picture with room to spare. Encoding and decoding add a frame or two of latency to the bottom screen; the top screen is unchanged.

## Build

```bash
scripts/build_azahar.sh <work folder>
```

It fetches Azahar at the commit in `AZAHAR_COMMIT` with its submodules into `<work folder>/azahar`, applies `patches/*.patch`, copies `overlay/` over it and runs
Azahar's own Android build (`assembleVanillaRelease`) and `:screen:assembleRelease`; the APKs land in `<work folder>/out`. It needs JDK 17 and the Android SDK
(`ANDROID_HOME`) with `cmake;3.30.3`; Gradle fetches NDK 27.3. The APKs are signed with `~/.android/debug.keystore`; keep that file to install later builds over
earlier ones. Gradle runs with [`maven-mirror.init.gradle`](maven-mirror.init.gradle), Google's mirror of Maven Central, because Maven Central answers shared
addresses with 429 at times.

[`.github/workflows/android-azahar.yml`](../.github/workflows/android-azahar.yml) runs the same script on every push that touches this folder and publishes a
pre-release `azahar-build-<run>` with both APKs; with the repository secret `NX_DEBUG_KEYSTORE` set (as for the Z Flip5 build) every build has the same key.

## Changing it

- Azahar's code changes only through `patches/` (edits to its files) and `overlay/` (new files, copied at the same paths). To make a patch: run the script once,
  edit `<work folder>/azahar`, and write `git -C <work folder>/azahar diff > azahar/patches/0001-screen-link.patch` (new files go to `overlay/` instead).
- Moving to another Azahar commit is a version bump: change `AZAHAR_COMMIT`, check that the patch applies (`git apply --check`), build, test on devices, and say
  so in the commit. The pinned commit is from Azahar's master branch after release 2127.1, whose secondary-display code the patch is written against.
- The two apps must speak the same `Wire.VERSION`; raise it when a message changes and ship both APKs together.

## Status

Built and compiled (the screen app and Azahar's Java and Kotlin locally; the whole build in CI). Not yet run on devices: the first runs on a phone and a tablet
are to show whether the USB link opens in both roles, the picture's latency, and touch. Logs: `adb logcat -s ScreenLink BananaScreen` on either device.

## Licence

Azahar is GPL-2.0-or-later (its Android app GPL-3.0-or-later); Banana 3DS, the patch and the overlay are GPL-3.0-or-later, and so is Banana Screen, which shares the
link code. Each APK's source is this folder and Azahar at the pinned commit. See also [android/NOTICE.md](../android/NOTICE.md).
