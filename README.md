# Smart-DeX · dex-desktop

Use Android apps in a live Windows window over USB. The no-root Android server creates a separate virtual display and streams H.264 video to a Python client. The Windows client forwards mouse and keyboard input to that display and stays connected until you close it. It shows one Android app at a time.

## Start the live desktop

1. Connect and unlock your Android device (API 34 or later). Authorize USB debugging on a trusted PC. Run `adb devices` to confirm the device is ready. If several devices are present, set `ANDROID_SERIAL` before launching.
2. **Double-click `start.bat`** or run `.\start.bat` from the project folder in PowerShell. Leave the console open during the session. The launcher checks dependencies, builds and pushes the server, and opens Smart-DeX.
3. Click an app or type its name and press Enter. Try Calculator first. Click **Apps** to switch to another app. Close the Smart-DeX window to disconnect and release the virtual display.

The app picker lists launchable packages reported by Android. It uses friendly names for common apps and estimates other names from the package ID. Hover over a tile to see its package. Some apps or device builds restrict secondary displays, remote input, or protected content.

| Action | Control |
|---|---|
| Open the app picker | Apps or Ctrl+Space |
| Search or change page | Type in the app picker, or use the wheel or arrow keys |
| Back or clear search | Back or Esc |
| Full screen | F11 |
| Interact | Click, drag, scroll, type, or press navigation keys |
| Horizontal scroll | Shift+wheel |

The live client keeps the most recent decoded frame, resizes it in a worker, and reuses a Windows bitmap. A stationary app can stop producing new frames until it changes. Live mode does not save a video. The existing ten-second recording test is independent and cannot receive clicks through a video player.

## Requirements

Use Windows 11, Python 3.12 with Tk and pip, JDK 17, Android SDK Platform 35 or newer, SDK Build-Tools, and `adb` on PATH. Set `JAVA17_HOME` if JDK 17 is outside the usual installation folders. The build uses `ANDROID_HOME`, falling back to `%LOCALAPPDATA%\Android\Sdk` if unset. It selects the newest installed eligible platform and Build-Tools.

On the first launch, missing video dependencies (PyAV and Pillow) are installed from wheels into `windows-client\.deps`. The server and diagnostic probe have no third-party dependencies. To install the Windows dependencies separately, run the following in PowerShell with Python 3.12.

```powershell
py -3.12 -m pip install --only-binary=:all: --target windows-client\.deps -r windows-client\requirements.txt
```

## Optional recording test

Close the live window first. Use this test to diagnose video capture, without running the Windows client. FFplay is optional and only used to play the saved file.

From the repository root, run this in the first PowerShell window.

```powershell
.\android-server\build.bat run
```

The script compiles with `javac --release 11`, runs D8 for API 34, and pushes `android-server\out\server.dex` to `/data/local/tmp/server.dex`. The server prints its detected API level and waits for both sockets. Running `build.bat` without `run` stops after the push. If the push fails, check ADB before starting the probe.

In a second PowerShell window, run the following from the same directory. The probe writes `capture.h264` in the current directory.

```powershell
py -3.12 tools\probe.py
ffplay capture.h264
```

If you do not have the Python launcher, use your Python 3.12 executable in place of `py -3.12`. Expect a DEXV v1 header with a positive display ID, then frame and keyframe counts. Check that Settings appears in the recording and that the physical screen stays on its previous content. The probe removes its ADB forwards on exit. The server releases the display and encoder on disconnect. Restart it before another probe.

## Custom settings

After a successful push, the server can be started directly with defaults or with any of the following overrides.

```powershell
adb shell CLASSPATH=/data/local/tmp/server.dex app_process / com.dexclone.server.Main width=1920 height=1080 dpi=180 fps=60 bitrate=8000000
```

DPI is clamped to 160–220. If the device refuses the requested trusted display flags, startup fails and prints the Android exception. Input injection requires a positive display ID. If Android rejects the display assignment, the event is dropped. For mouse packets, send the button mask **after** each change. Text uses the device's virtual keyboard character map. Unmappable code points are logged.

The [wire protocol](docs/PROTOCOL.md) uses big-endian lengths and timestamps. The probe needs both local ports 27183 and 27184 free. Use only a trusted ADB connection. A recording can contain personal information. Captures and build outputs are excluded from Git.

## Host tests

After installing the client dependencies and compiling the server, run these commands from the repository root in PowerShell with JDK 17 on PATH. The example uses API 36. Change `android-36` to the platform selected by your build if needed.

```powershell
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
javac --release 11 -cp android-server\out\classes -d android-server\out\tests tests\StreamChecks.java tests\ProtocolTest.java
java -cp "android-server\out\tests;android-server\out\classes;$sdk\platforms\android-36\android.jar" com.dexclone.server.ProtocolTest
py -3.12 -m unittest discover -s tests -v
```

These tests cover protocol decoding, malformed and truncated records, AVC framing, retrying socket pairs, writing payloads, cleaning up forwards, display-specific focus, pointer mapping, coalesced movement, keyboard packets, and idle frame resizing. Device verification still requires a live Android session.

## Attribution

The Android startup, shell context, virtual display and input reflection code adapts [scrcpy](https://github.com/Genymobile/scrcpy) by Genymobile and Romain Vimont under the [Apache License 2.0](docs/scrcpy-LICENSE.txt). The adaptations use the Milestone 1 display flags, fail closed on display assignment errors, and implement a separate socket protocol.

The upstream references are [Workarounds](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/Workarounds.java), [FakeContext](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/FakeContext.java), [DisplayManager](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/wrappers/DisplayManager.java), [InputManager](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/wrappers/InputManager.java), and [NewDisplayCapture](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/video/NewDisplayCapture.java).
