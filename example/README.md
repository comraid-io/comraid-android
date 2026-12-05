# ComRaid Android example

A small app that uses the local `:comraid` module: configure, request permission, register,
Login / Logout, an event log, and opened / deep link handling. `applicationId` is
`io.comraid.example.android`.

## Setup

Run from the `comraid-Android` directory.

1. Set your App ID and API base URL, then rebuild after any change:

   ```bash
   cp example/comraid.properties.example example/comraid.properties
   ```

   The default `http://10.0.2.2:8080` reaches a local API from the emulator. For a physical
   Android phone, use your computer's LAN address. Cleartext http is allowed in debug builds only.

2. For push, put your Firebase config at `example/google-services.json` (gitignored). The Android
   app registered in Firebase must use the package name `io.comraid.example.android`, and your
   ComRaid Project needs the FCM credentials of the same Firebase project.

Without `google-services.json` the app still builds and runs, but `register` fails (no push
token), so Login and Logout fail too. Use an emulator image with Google Play services for push.

## Run

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"  # macOS, if no JDK is set
emulator -avd Pixel_9_Pro &
./gradlew :example:installDebug
adb shell am start -n io.comraid.example.android/.MainActivity
adb logcat -s ComRaidExample
```

`emulator` and `adb` are in `$ANDROID_HOME/emulator` and `$ANDROID_HOME/platform-tools`.

## Try it

1. **Request permission** (also registers), or **Register** if permission is already granted.
2. Enter an External user ID and tap **Login**, later **Logout**.
3. **Show test notification**, then tap it in the shade: the log shows `opened` and the deep link.
   This needs notification permission but no Firebase.
4. **Countdown timer** shows a 2 minute live countdown; **Remove countdown** cancels it.
   **Pinned notification** shows an ongoing Local notification (Android 14+ can still swipe it
   away); **Remove pinned** removes it. Neither needs Firebase.
5. Open a deep link from the shell:

   ```bash
   adb shell am start -a android.intent.action.VIEW -d "comraidexample://orders/42" io.comraid.example.android
   ```
