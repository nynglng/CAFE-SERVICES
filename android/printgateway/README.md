# Print Gateway (Android)

Sits between Loyverse POS and the receipt printer so the receipt can be
restructured on its way through.

## Why this shape

Loyverse cannot change its receipt layout and has no hook for injecting text
into a print. What it *can* do is print to an **Ethernet printer at an IP
address you type in**. So the gateway becomes that printer: it listens on port
9100 — the port every ESC/POS network printer listens on — and Loyverse is
pointed at the device's own address. What arrives is precisely the byte stream
that would have gone to the paper.

```
Loyverse POS ──TCP 9100──► Print Gateway ──► (restructure) ──► Bluetooth or USB printer
   (same Android device)        │
                               └──► on-screen preview of every job
```

Because the POS and the gateway are on the same phone, printing itself needs
no network and no cloud webhook. Only issuing voucher codes talks to Omada.

## Status

In daily use at a cafe since August 2026, over Bluetooth. USB printers
(an OTG cable from the till) arrived in v1.2. What it does, what was learned
on site and what is still open live in [docs/HANDOFF.md](../../docs/HANDOFF.md).

## Build and install

No Gradle. The app needs no AndroidX and no Kotlin, so the SDK's own tools are
enough and a rebuild takes seconds:

```bash
./build.sh          # build only
./build.sh install  # build, install, launch
```

It expects the Android SDK at `%LOCALAPPDATA%\Android\Sdk` and a JDK at
Android Studio's bundled `jbr`. Override with `ANDROID_SDK`, `JAVA_HOME_WIN`,
`BUILD_TOOLS_VERSION`, `PLATFORM`.

## Pointing Loyverse at it

1. Open Print Gateway; note the addresses it lists
2. Loyverse POS → Settings → Printers → add a printer
3. Choose a generic ESC/POS model, and enter the gateway's IP
   - `127.0.0.1` if Loyverse accepts it (same device, works with no network)
   - otherwise the Wi-Fi address, e.g. `192.168.1.7` (needs Wi-Fi up)
4. Tap **Print test** in Loyverse — it should appear in the gateway

## Testing without Loyverse

Send a canned receipt from a PC over adb:

```bash
adb push receipt.bin /data/local/tmp/receipt.bin
adb shell "nc -w 3 127.0.0.1 9100 < /data/local/tmp/receipt.bin"
```

Note that `adb forward tcp:9100 tcp:9100` did **not** work for this — the
connection is accepted at the PC end but never reaches the app. Send from the
device's own shell as above, which is also the path Loyverse will use.

On Git Bash, prefix adb commands with `MSYS_NO_PATHCONV=1` or it rewrites
`/data/local/tmp` into a Windows path.

## Layout

```
AndroidManifest.xml
build.sh                     aapt2 + javac + d8 + apksigner, no Gradle
src/.../MainActivity.java    the preview screen
src/.../PrintServerService.java  foreground service holding the socket
src/.../EscPosDecoder.java   ESC/POS byte stream -> lines + styling
src/.../PrintJob.java        one job, and how it would look on paper
```

The service is a foreground service on purpose: the POS will be the app in
front, and a background socket would be killed the moment the screen slept.
