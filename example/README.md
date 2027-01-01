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

The app is written with Jetpack Compose and Material 3. The SDK itself does not depend on Compose.
A status card shows what works at the moment, and the event log stays at the bottom of every tab.

- **Local** (no server or Firebase needed): show a Local notification and tap it, show one with a
  picture and the bundled chime, show or
  schedule one with action buttons, pin one, run a timer
  with a Countdown Notification (pause, resume, cancel), and schedule a reminder.
- **When a push arrives while the app is open** (Local tab): choose what the example's foreground handler does (none,
  show it, its own popup, a Local notification, or ignore it) and the value of `displayForegroundNotifications`, then
  send a push. With no handler the push shows by itself; with one, only the handler or the value `true` shows it.
- **Account** (needs Firebase and a reachable server): request permission, **Register**, **Login** /
  **Logout**, save a user attribute, and opt in or out of push and In-app messages. Buttons stay greyed
  out until the step before them has succeeded.
- **Notification permission**: the SDK reports it to ComRaid on **Register**, after **Request permission**, and when
  the app comes back to the front after a change in Settings. The Dashboard shows it on the Contact's Endpoint.
  **Report permission** is for apps that show their own prompt.
- **Diagnostics**: consent, the reporting switch and the log level. SDK failures appear in the event log.

The app bundles a sound, `res/raw/chime.wav`. To hear it on a push, create a Category in the Dashboard with **Sound**
set to **Custom** and the name `chime`, then send in that Category. Android 8 and later ignores a sound set on the
Notification itself, and keeps a Category's first sound until the app is reinstalled.

## Detach a phone from your server

See what happens when your server removes a user's devices:

1. **Register**, then **Login** as `asha`.
2. Detach the user with a Secret API key:

   ```bash
   curl -X DELETE "$COMRAID_API/contacts/asha/endpoints" -H "Authorization: Bearer $COMRAID_API_KEY"
   ```

3. **Login** as `ravi`. It works without registering again: the SDK notices the old Subscription is gone and
   registers a fresh one. **Logout** works too, and so does closing and reopening the app. Nobody is logged back in as `asha`.

After reopening, the app still says it is logged in as `asha`: that is the example's own note, and the SDK does not
tell the app about a detach. **Save attribute** then fails until you log in again.

## Deep link

Open a deep link from the shell:

```bash
adb shell am start -a android.intent.action.VIEW -d "comraidexample://orders/42"
```
