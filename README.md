# Phone Screen

See and operate an Android phone (8 or later) from a laptop's browser. The app runs on the phone
and is the server; the laptop needs nothing but Chrome, Edge or Firefox.

1. Install the APK, open **Phone Screen** and tap **Shuru karein**. Allow Android to share the screen.
2. The app shows an address such as `192.168.1.5:8080`. Type it into the laptop's address bar.
   Both devices have to be in the same Wi-Fi.
3. The first time, the phone and the laptop show the same number. Tap **Haan, jorein** on the phone.

To use the laptop's mouse and keyboard on the phone, turn on **Phone Screen** in Android's
accessibility settings. The app has a button that leads there. Android 13 and later may first need
App info > ⋮ > **Allow restricted settings**.

## Good to know

- Android asks for permission every time sharing starts. No app can skip that.
- Locking the phone can end the sharing, depending on the Android version. The app keeps the
  screen on while a laptop is connected.
- Banking apps, some passwords and protected films show up black. Sound stays on the phone.
- The connection is not encrypted (`http`), so use it in your own Wi-Fi only. The app answers on
  Wi-Fi, hotspot and USB, never on mobile data, and only while sharing is on.
- To forget all laptops, clear the app's storage in Android's settings.

## How it works

```
app/src/main/
├── assets/                  the page the laptop opens
└── java/app/phonescreen/
    ├── MainActivity.java    start, stop, address, "is this your laptop?"
    ├── ScreenService.java   runs while sharing; connects the parts below
    ├── ScreenCapture.java   screen to JPEG, only as fast as the laptop draws
    ├── LaptopLink.java      who may connect, flow control, incoming mouse and keys
    ├── WebServer.java       small HTTP and WebSocket server
    ├── ControlService.java  touches and types (accessibility service)
    └── LocalNetwork.java    the phone's Wi-Fi address
```

Build with `./gradlew assembleRelease`. It makes two versions: `full`, and `watch`, which only shows the screen and has
no accessibility service, for phones that refuse to install the full one. `ControlService` lives in `src/full`. Keep `signing.keystore`: updates only install over the old
app if they are signed with the same key.

## Ready-made files

`apk/PhoneScreen.apk` has the mouse-and-keyboard version; `apk/PhoneScreen2.apk` only shows the
screen. Install one on the phone and open it. `signing.keystore` is the standard Android debug key
(password `android`) — it is kept here only so rebuilt versions install over the old app; it is not
a real secret.
