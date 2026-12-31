<p align="center">
  <img src="docs/banner.png" alt="Home on Fire" width="640">
</p>

<p align="center">
  <a href="https://github.com/toolicious/home-on-fire/releases/latest"><img src="https://img.shields.io/github/v/release/toolicious/home-on-fire?label=release" alt="Latest release"></a>
  <a href="./LICENSE"><img src="https://img.shields.io/github/license/toolicious/home-on-fire" alt="License"></a>
  <a href="#compatibility"><img src="https://img.shields.io/badge/Fire%20OS-6%2C%207%20%26%208-B61414" alt="Fire OS 6, 7 and 8"></a>
</p>

# Home on Fire

**Home on Fire** is a small Android app for Fire TV that
redirects the remote's <kbd>⌂ Home</kbd> button to a launcher of
your choice. Optionally also launches that target automatically
at device boot, so the Fire TV wakes up on your launcher instead
of the Amazon home screen.

Unlike older launcher-replacement tools, **Home on Fire** works
on current Fire OS 8.x (as of May 2026), and on Fire OS 6 and 7
(see [Compatibility](#compatibility)), because it redirects the
<kbd>⌂ Home</kbd> button rather than trying to override the home activity itself.

> [!NOTE]
> This page describes the [beta](https://github.com/toolicious/home-on-fire/releases/tag/v1.5.2-dev02) of 2.0.0. In 1.5.2, <kbd>⌂ Home</kbd> reacts slower and some of the options below are missing.

> [!IMPORTANT]
> **Fire OS 7: Home no longer has to wait 5 seconds, but we could only test that in an emulator.**
>
> After a Home press, Fire OS 7 holds back every app for up to 5 seconds (an "app-switch lock"). Home on Fire now has Android's alarm service start your launcher, and the lock doesn't apply to it. If that doesn't work on your device, your launcher still comes up after those 5 seconds, and a loading animation (or a plain black screen, your choice) covers the wait. Fire OS 8 has no such lock.
>
> We don't have a Fire OS 7 device. Please tell us in [issue #18](https://github.com/toolicious/home-on-fire/issues/18) if it works on yours. Press <kbd>⌂ Home</kbd> once, then look at the **Home delay** line on the diagnostic log screen. It shows `skipped by alarm start` if it works and `up to 5 s` if it doesn't.
>
> If Home stays slow, you can map a spare remote button to your launcher (in the app, under **Map custom buttons**). A color, number or media key never goes through Home, so nothing holds it back.


<!-- App configuration screen -->

![Home on Fire configuration screen](docs/screenshot.png)

Package: `io.github.toolicious.homeonfire`

---

## Contents

- [TL;DR](#tldr)
- [Compatibility](#compatibility)
- [Why this exists](#why-this-exists)
- [Features](#features)
- [Installation](#installation)
- [Building from source](#building-from-source)
- [Known limitations](#known-limitations)
- [Privacy](#privacy)
- [License](#license)
- [Credits](#credits)

---

## TL;DR

**Install** (from your computer, with Android `platform-tools`
on PATH):

```
adb connect <fire-tv-ip>:5555
adb install home-on-fire.apk
adb shell pm grant io.github.toolicious.homeonfire android.permission.WRITE_SECURE_SETTINGS
```

On Fire OS 6, run this instead of the last line:

```
adb shell appops set io.github.toolicious.homeonfire SYSTEM_ALERT_WINDOW allow
```

**Set up on the TV:** open **Home on Fire**, click **Choose target
app…** at the top and pick your launcher. Then turn on the first switch
right below it (**Accessibility service**, or **Background service** on
Fire OS 6).

**Remote control buttons at a glance:**

- <kbd>⌂ Home</kbd> in a third-party app: opens your target instead of
  Amazon home.
- <kbd>⌂ Home</kbd> pressed twice within 1 s: opens Amazon home.
- <kbd>⌂ Home</kbd> long-press: switches between target and Amazon home (may
  briefly show Quick-Settings; <kbd>↩ Back</kbd> dismisses).
- <kbd>↩ Back</kbd> or <kbd>◉ OK</kbd> on the focused Home icon on Amazon home
  screen: opens your target.
- <kbd>☰ Menu</kbd> long-press (~ 500 ms): opens our config screen.
- A **custom-mapped button** (if set up): opens your target launcher, or
  jumps to Amazon home, instantly.
- A mapped branded button (<kbd>⊞ Apps</kbd> and similar): opens the app you
  picked, after a brief flash.

Fire OS 6 only has the first two.

**Privacy:** fully local. No network access, no telemetry, no
analytics, no data collection of any kind. See
[Privacy](#privacy) for details.

---

## Compatibility

**<ins>Fire OS 8</ins>: Supported**<br>
Built and tested on Fire OS 8.1.7.4 to 8.1.8.6 on an Amazon Ember
TV. Should also work on older Fire OS 8.x builds out of the box. The
app targets Android API 34 with a minimum of API 21.

**<ins>Fire OS 14</ins>: Works, based on user reports**<br>
Reports cover Fire TVs from TCL and Insignia. We don't have one of these
TVs to test on. <kbd>⌂ Home</kbd> also opens the TV's quick settings
there when you hold it. Turn off the long-press escape if that gets in
the way. Turn on **Fix volume or sound problems** on the diagnostic log
screen if the volume only changes by one step when you hold the button.
If the Accessibility service switch doesn't stay on, run this once:
`adb shell appops set io.github.toolicious.homeonfire ACCESS_RESTRICTED_SETTINGS allow`

**<ins>Fire OS 7</ins>: Supported**<br>
Confirmed by users on Fire OS 7.7.1.3 to 7.7.1.8. Android 9 holds back
every app for up to 5 seconds after a <kbd>⌂ Home</kbd> press (the
app-switch lock). Android's alarm service starts your launcher instead,
and the lock doesn't apply to it.

An alarm normally has to be at least 5 seconds away. So while **Replace
⌂ Home button** is on, the app sets `min_futurity` to 0 in the system
setting `alarm_manager_constants`. Other values in that setting stay as
they are, and the old value comes back when you turn **Replace ⌂ Home
button** or the accessibility service off. If you uninstall the app
without doing that first, this removes the setting:
`adb shell settings delete global alarm_manager_constants`

We could only test this in an emulator with Android 9. Please report in
[issue #18](https://github.com/toolicious/home-on-fire/issues/18) how it
works on your device. If the alarm doesn't fire, your launcher comes up
after the 5 seconds, behind a loading animation or a plain black screen.

<p align="center">
  <img src="docs/loading-animation.png" alt="Home on Fire loading animation" width="640"><br>
  <em>The loading animation shown while Fire OS 7 holds your launcher back.</em>
</p>

**<ins>Fire OS 6</ins>: Supported, with limits**<br>
Tested on Fire OS 6.7.1.1. Home on Fire opens your launcher with
<kbd>⌂ Home</kbd>, after a boot and after a longer standby. Press
<kbd>⌂ Home</kbd> twice to get to Amazon home.

Custom buttons, the <kbd>☰ Menu</kbd> long-press and the long-press
escape aren't available because Fire OS 6 doesn't start the
accessibility service they need. <kbd>⌂ Home</kbd> uses a small
background service instead. It needs one ADB command, see
[Installation](#installation).

**<ins>Fire OS 5</ins>: Untested**<br>
The app uses the same background service there. Your launcher will
probably take up to 5 seconds after a <kbd>⌂ Home</kbd> press.

**<ins>Vega OS</ins>: Not supported**<br>
Since October 2025 Amazon has started
rolling out a new **Vega OS** (a Linux-based system built on
React Native, not Android) on new Fire TV devices, starting with
the *Fire TV Stick 4K Select*. All future Fire TV Sticks are
confirmed to ship on Vega OS, and **sideloading is no longer
officially supported on those devices**: only apps from the
Amazon Appstore can be installed. Existing Fire OS devices stay
supported; for any new purchase, check the OS first.

**Tested it on another device?** Please add your result to the
[compatibility reports thread](https://github.com/toolicious/home-on-fire/issues/2).

---

## Why this exists

On Fire OS 8 the <kbd>⌂ Home</kbd> button always pulls you back to Amazon's
launcher. Third-party launchers install fine but can't catch the
key. The AOSP machinery (`pm set-home-activity`, the long-press
picker) is closed to sideloaded apps, and the September 2025
patch shut the last system-user exploits older workarounds relied
on.

**Home on Fire** works around it with an Accessibility Service. Fire OS
tells every open window about a <kbd>⌂ Home</kbd> press
(`View.onCloseSystemDialogs` with the reason `homekey`, meant for
closing dialogs). The service keeps an invisible one-pixel window to
hear about it, then launches the configured target on top of Amazon
home. If that message never comes, it watches for the Amazon home
activity instead. **Redirect, not replacement**: Amazon's launcher
might flash for ~250 ms, and it stays the OS-level home activity.

On Fire OS 6 a normal background service keeps that window. Fire OS 6
has the 5 second lock as well, but it lets the app in front start
another one. So the service first brings an invisible screen of its own
to the front, and that one opens your launcher.

---

## Features

On Fire OS 6 you get <kbd>⌂ Home</kbd>, the double press and **Launch on
boot**. The rest needs the accessibility service.

| | |
|---|---|
| **Replace <kbd>⌂ Home</kbd> button** | Short-press in a third-party app opens your target instead of Amazon home. <kbd>↩ Back</kbd> or <kbd>◉ OK</kbd> on the focused Home icon returns to target. |
| **Escape to Amazon home** | Long-press <kbd>⌂ Home</kbd> or press it twice within a second to reach the real Amazon home. Each can be turned off separately. |
| **Launch on boot** | Opens your launcher instead of Amazon home after a boot. With **Replace <kbd>⌂ Home</kbd> button** on, it does the same after standby. If another app is already open, it stays open. |
| **<kbd>☰ Menu</kbd> long-press shortcut** | Hold the <kbd>☰ Menu</kbd> button for half a second from inside the target or any Amazon screen. Opens our config screen. |
| **Fix volume or sound problems** | Opt-in, off by default, on the diagnostic log screen (the button next to **Verbose logging** opens it). Try it if the volume only changes by one step when you hold the button, or if an app loses its sound while Home on Fire is on. Home on Fire then reads the remote only in your launcher and on Amazon's own screens. In other apps, mapped key-code buttons stop working, and the <kbd>☰ Menu</kbd> long-press no longer opens the config screen from Amazon apps like Prime Video. On TVs, the Input button may open your launcher instead of the input list. <kbd>⌂ Home</kbd> and mapped app buttons keep working. |
| **Use the old Home method** | Opt-in, off by default, on the diagnostic log screen as well. Try it if <kbd>⌂ Home</kbd> opens your launcher at the wrong moment or stops working. Home on Fire then waits for the Amazon home screen before it opens your launcher, like it did in 1.5.2. <kbd>⌂ Home</kbd> reacts slower that way, and on Fire OS 7 it can take up to 5 seconds again. For a double press, leave a short pause between the two presses, or they count as one. |
| **Map custom buttons** | Opt-in, off by default. Bind spare buttons: one to your launcher, one to Amazon home, and up to 20 **Custom** ones to any app. Key-code buttons (color, number, channel, media) are instant and reliable. App-opening buttons (<kbd>⊞ Apps</kbd>, Live TV, Netflix) are detected by what they open, so they flash briefly and a fast press or slow device can miss. A button that only opens Amazon home (some Fire OS 8 Live TV buttons) can't be mapped, and the app says so. |

---

## Installation

**Home on Fire** is sideload-only. There is currently no store release.

<a name="path-a-install-without-adb"></a><a name="path-b-install-via-adb"></a>

You need ADB once, from a computer or an Android phone. The app needs a
permission that only ADB can grant. After that one command you never need
ADB again.

### 1. Enable ADB on the Fire TV

On the Fire TV remote:

1. Open **Settings → My Fire TV → Developer Options**.
   (If this entry is hidden, go to **About**, scroll to the
   **Fire TV Stick / Cube** line, and click it seven times until
   it tells you developer mode is unlocked.)
2. Set **ADB debugging** to **On**.
3. Note the IP shown under **Settings → My Fire TV → About →
   Network**. Looks like `192.168.x.x`.

### 2. Get ADB

Two options:

- **On a computer.** Download Google's `platform-tools` zip from
  <https://developer.android.com/tools/releases/platform-tools>
  (Windows / macOS / Linux). Extract it and open a terminal in
  that folder. You don't need the full Android SDK.
- **On an Android phone.** Install
  [Termux](https://github.com/termux/termux-app) from F-Droid or
  the GitHub releases page (the Play Store build is outdated),
  then run `pkg update && pkg install android-tools` to get
  `adb` into PATH.

iOS is not practical: Apple's sandbox blocks third-party `adb`
binaries, no maintained equivalent.

The commands below use plain `adb`. On a computer in the
platform-tools folder, prefix it with `./` (POSIX) or `.\`
(PowerShell). On Termux it's already on PATH.

### 3. Connect

```
adb connect <fire-tv-ip>:5555
```

The first time, the Fire TV will pop up a "Allow USB debugging?"
prompt. Confirm it on the TV. After that, `adb devices` should
list `192.168.x.x:5555` as `device`.

### 4. Install the app

Download `home-on-fire.apk` from the GitHub release page (or
fetch it directly):

```
curl -L -o home-on-fire.apk \
  https://github.com/toolicious/home-on-fire/releases/latest/download/home-on-fire.apk
```

> [!NOTE]
> This downloads 1.5.2, which doesn't work on Fire OS 6. For the beta, use this link instead: <https://github.com/toolicious/home-on-fire/releases/download/v1.5.2-dev02/home-on-fire.apk>

Then install:

```
adb install home-on-fire.apk
```

For updates, add `-r`:

```
adb install -r home-on-fire.apk
```

You can also download the APK on the Fire TV itself. Install the
**Downloader** app from the Amazon Appstore and enter the code `8579047`.
It always gets the latest release, not the beta. Fire OS asks once if it may
install apps from unknown sources. You still need ADB for step 5.

### 5. Grant the permission

The command depends on your Fire OS version. You'll find it under
**Settings → My Fire TV → About**.

Fire OS 7, 8 and 14:

```
adb shell pm grant io.github.toolicious.homeonfire android.permission.WRITE_SECURE_SETTINGS
```

Fire OS 6:

```
adb shell appops set io.github.toolicious.homeonfire SYSTEM_ALERT_WINDOW allow
```

You only run it once. The permission survives reboots and updates.

> [!TIP]
> Typing into a shell prompt on the Fire TV itself? Phone apps that connect to the Fire TV (not Termux) and the shell window of PC tools like ADBLink put you inside the device's own shell. There is no `adb` command there. Run just the inner part, without the `adb shell` prefix. On Fire OS 7, 8 and 14 that's `pm grant io.github.toolicious.homeonfire android.permission.WRITE_SECURE_SETTINGS`

### 6. Set up the app

1. Open **Home on Fire** from the apps grid on the TV, or from the same
   terminal:

   ```
   adb shell am start -n io.github.toolicious.homeonfire/.MainActivity
   ```
2. Click **Choose target app…** at the top of the app and pick your
   launcher. Any installed launcher / TV app that declares
   `CATEGORY_LEANBACK_LAUNCHER` or `CATEGORY_LAUNCHER` shows up.
3. Turn on the first switch right below it. It's called **Accessibility
   service (required)**, or **Background service (required)** on Fire OS 6.
   You only find it here in the app, not in the Fire TV settings.

If the switch turns itself off again, the permission from step 5 is missing.
The app then shows you the command.

### All commands in one block

Steps 3 to 6 for re-runs or copy-paste:

```
# Download the APK (skip if you already have it on disk)
curl -L -o home-on-fire.apk \
  https://github.com/toolicious/home-on-fire/releases/latest/download/home-on-fire.apk
# That is 1.5.2. For the beta (needed on Fire OS 6), use this link instead:
# https://github.com/toolicious/home-on-fire/releases/download/v1.5.2-dev02/home-on-fire.apk

# Connect (Fire TV IP from Settings → My Fire TV → About → Network)
adb connect <fire-tv-ip>:5555

# Install (use -r for updates over an existing install)
adb install home-on-fire.apk

# Grant the permission, only once. Fire OS 7, 8 and 14:
adb shell pm grant io.github.toolicious.homeonfire android.permission.WRITE_SECURE_SETTINGS

# Fire OS 6, instead of the line above:
adb shell appops set io.github.toolicious.homeonfire SYSTEM_ALERT_WINDOW allow

# Open the app
adb shell am start -n io.github.toolicious.homeonfire/.MainActivity
```

<p align="center">
  <a href="https://www.youtube.com/watch?v=nek5TjledNM"><img src="docs/techdoctoruk-walkthrough.jpg" alt="TechDoctorUK pressing Home with Home on Fire running" width="640"></a><br>
  <em><a href="https://www.youtube.com/watch?v=nek5TjledNM">Video walkthrough by TechDoctorUK</a> (recorded on version 1.1.3).</em>
</p>

---

## Building from source

The build pipeline is deliberately tiny. No Gradle, no AppCompat,
no XML layouts. Just `aapt2` + `javac` + `d8`.

```
git clone https://github.com/toolicious/home-on-fire
cd home-on-fire
./build.ps1 -NoBump        # PowerShell wrapper
```

Defaults:

- `minSdkVersion 21`, `targetSdkVersion 34`.
- The build script expects a keystore outside the repo, at
  `../../_signing/home-on-fire.keystore`. Generate your own with
  `keytool -genkey -v -keystore ...`. Next to it, create the file
  `home-on-fire.properties` with the line
  `storePass=<keystore password>`.
- Without `-NoBump`, the script raises the versionCode and the last part
  of the version name first. That needs a plain name like `1.5.2`. With
  `1.5.2-dev02` it stops.
- The build script pushes the APK to a connected ADB device on
  success. Pass `-NoInstall` to skip that step. It also runs the
  plain-Java checks in `test/` and stops if one fails.

Manual pipeline if you'd rather not use the script:

1. `aapt2 compile --dir res -o build/res-compiled.zip`
2. `aapt2 link -o build/unsigned.apk -I <android.jar>
   --manifest AndroidManifest.xml -R build/res-compiled.zip
   --java build/gen --auto-add-overlay --min-sdk-version 21
   --target-sdk-version 34`
3. `javac -encoding UTF-8 -source 8 -target 8
   -classpath <android.jar> -d build/classes <sources>`
4. `d8 --lib <android.jar> --output build/dex <classes>`
5. Inject `classes.dex` into the APK with `jar uf`.
6. `zipalign -p 4 build/unsigned-with-dex.apk build/aligned.apk`
7. `apksigner sign --ks <keystore> --out home-on-fire.apk
   build/aligned.apk`

---

## Known limitations

- **Amazon home can flash briefly** at a <kbd>⌂ Home</kbd>
  press. Fire OS always opens it first. We can't avoid that because Amazon
  has closed the other ways.
- **On Fire OS 7, your launcher can still take up to 5 seconds** after a
  <kbd>⌂ Home</kbd> press, if the alarm start doesn't work on your device
  (see [Compatibility](#compatibility)). A loading animation covers the
  wait.
- **On Fire OS 6, Amazon home can show briefly after a boot**, until your
  launcher has loaded. Fire OS always opens it first.
- **A kids profile can lock you in** if your custom launcher (Projectivy,
  for example) is set to claim <kbd>⌂ Home</kbd> itself, because the
  long-press panel is the only way to switch profiles there. Turn
  **Replace ⌂ Home button** off to get out.
- **Buttons that only open Amazon home can't be mapped.** Some Fire OS 8 Live
  TV buttons open Amazon's home screen, not a distinct app, so it can't be
  told from Home. The app shows a message if you try. If a branded button
  such as Live TV or Prime Video sends you back to your launcher or can't
  be mapped, check that debloating didn't disable the app it opens.
- **<kbd>⌂ Home</kbd> is less reliable if Fire OS doesn't announce it.**
  Fire OS 8.1.8.6 tells apps about each Home press. We don't know yet if
  every version does. Without that, a double press only works once your
  launcher has shown up, <kbd>⌂ Home</kbd> does nothing while Amazon home
  is already open, and a press right after <kbd>◉ OK</kbd> or
  <kbd>⊞ Apps</kbd> can open the wrong screen. The **Home button** line on
  the diagnostic log screen shows if your device does it. Please open an
  issue if it still says `no message yet` after a Home press.

---

## Privacy

**Home on Fire** is a fully local app and does not talk to any
network. Specifically:

- **No `INTERNET` permission.** Not declared in the manifest, so
  the OS will not even let the process open a socket. No
  analytics, no crash reporting, no auto-update check, no
  phone-home.
- **No data collection.** The only state the app stores is your
  in-app settings (target package, on/off toggles), which live
  in the app's private SharedPreferences directory on the
  device and never leave it.
- **Permissions declared, and only what's needed for the
  feature:**
    - `BIND_ACCESSIBILITY_SERVICE` for the <kbd>⌂ Home</kbd> button redirect.
    - `RECEIVE_BOOT_COMPLETED` for the optional launch-at-boot.
    - `WRITE_SECURE_SETTINGS`, granted manually via ADB. The app needs it
      to turn on its accessibility service (see
      [Installation](#installation)). On Fire OS 7 it also covers the alarm
      setting described under [Compatibility](#compatibility).
    - `SYSTEM_ALERT_WINDOW`, only on Fire OS 6 and older, for the
      invisible window that hears <kbd>⌂ Home</kbd> presses.

The source is open, so you can verify.

---

## License

[GPLv3-or-later](./LICENSE) (GNU General Public License,
version 3 or later). Fork freely; any modified version you
distribute must stay under GPL and ship its source.

---

## Credits

- The Android team for keeping `AccessibilityService` powerful
  enough that a redirect like this is still possible without root.
- [LtvLauncher](https://github.com/LeanBitLab/LtvLauncher), a
  tidy minimalist launcher used during development.
- [Projectivy Launcher](https://github.com/spocky/miproja1) as
  an inspiration for the accessibility-redirect trick on Fire OS.
