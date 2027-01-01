# Changelog

## Unreleased

### Changed

- **A foreground message listener now decides what shows while the app is open.** If your app calls `addForegroundMessageListener` and does not set `displayForegroundNotifications`, pushes no longer show by themselves while the app is open: call `presentNotification` in the listener, or set `displayForegroundNotifications` to `true` to keep the old behaviour. Apps without a foreground listener, and pushes that arrive in the background, are not affected.
- `ComRaidConfiguration.displayForegroundNotifications` is now `Boolean?`, where `null` (the default) means not set. Code that passes `true` or `false` compiles as before.
- **The default channel is heads-up.** `comraid.general` is now created at high importance, so Notifications without a Category show as banners. Existing installs keep the importance their channel already has: Android does not let an app raise it.

### Added

- **Category channels apply sound off, lock-screen visibility and badge.** A Category with sound `off` creates its channel with no sound, a lock-screen visibility other than `default` sets the channel's visibility, and `android_badge: false` turns off the app icon badge for it. Older servers that don't send the new fields keep today's behaviour. As always, Android applies these only when the channel is first created on a device.
- `ComRaidConfiguration.defaultChannelImportance` (`min`, `low`, `default`, `high`) and `defaultChannelSound` (`default`, `none`, or a `res/raw` name) on the default channel.

### Fixed

- **Configuring late no longer misses the first open.** When `configure` ran with the app already on screen, as it does in React Native, the SDK did nothing until the app was next brought back: no session, no in-app message fetch, and a changed notification permission went unreported.
- **The SDK recovers after your server detaches a device.** Before, `login()` and `logout()` failed on that phone until the app called `register()`. Now `login()` registers a fresh Subscription and tries once more, `logout()` counts as logged out, and the next session on app open registers a fresh anonymous Subscription. The previous user is never logged back in.
- **The stored user is cleared whenever registering returns a different Subscription**, because a new one starts out anonymous. `setAttributes` then reports that nobody is logged in instead of being refused by the server.
- **A permission report that gets a new Subscription back now keeps it**, instead of dropping its credential.
- **Custom sounds survive app updates.** A channel's sound was saved by resource number, which can change when the app is updated, so a Category could play the wrong sound or none. It is now saved by name. Channels already created on a device keep the old value until the app is reinstalled or the Category is replaced.

### Removed

- The SDK no longer reads `is_default` from the Category sync.

## 0.3.0

- Version aligned with `@comraid/react-native` 0.3.0 and the iOS SDK 0.3.0, which add the generic iPhone Live activity. No SDK code changes since 0.2.4: an Android live update is still started by your server.

## 0.2.4

### Added

- **`requestPermission(onResult)` without an Activity.** Call it at app start: if no screen is showing yet, the SDK waits and asks for notification permission as soon as one appears, so the prompt is not lost.

### Fixed

- **Two permission requests at once no longer lose a callback.** A second `requestPermission` while the system prompt is open used to replace the first callback, which then never fired. Now they share the one prompt and every caller gets the answer.

## 0.2.3

- Version aligned with `@comraid/react-native` 0.2.3 and the iOS SDK 0.2.3. No SDK code changes since 0.2.2.

## 0.2.2

### Added

- **Pushed countdowns can use the right-side style.** A push with `cr_countdown_style: right_side` (sent from the Dashboard or API as `content.push.countdown.style`) draws the timer to the right of the title and body and leaves it at `00:00` until it is tapped or swiped away. A pinned one keeps its time limit after zero. The image is not shown with this style. An unknown or missing style is `top`, as before.
- A tap on a pushed right-side countdown is still a push open: the opened report, deep link and action buttons all work, also after the notification has rested at zero or after a reboot.

### Changed

- **Emulators and devices without Google Play services.** A device that looks like an emulator (Android Studio, Genymotion, and best-effort BlueStacks, Nox, LDPlayer and MEmu markers) now registers with `is_emulator: true` in its device fields; real devices send nothing new. Push needs an emulator image with Google APIs or Google Play. Plain AOSP images and Huawei or Amazon devices have no FCM, so use a real device to test push. If Firebase Messaging is missing or not configured, `getToken()` and registration now fail with a clear `ApiError` instead of an `IllegalStateException` or `NoClassDefFoundError`. `ComRaid.getToken()` now throws on the main thread, like `registerBlocking()`. A Keystore key that exists but cannot be loaded now resets the stored Subscription and registers again, and `setExternalUserId` while storage is unreadable is recorded as a storage failure.
- **A bug in ComRaid can no longer crash your app at the points where Android calls into the SDK.** Receiving a push, a token refresh, a restart, an alarm, a dismissed notification and a tap on a notification are each guarded. An unexpected error there is recorded as a failure event (`entry_message`, `entry_token`, `entry_boot`, `entry_alarm`, `entry_dismiss`, `entry_open`) and the work is skipped, which can cost one notification. Out-of-memory and stack-overflow errors are not hidden.
- **Crashes inside ComRaid are recorded for the next start.** The SDK now sits in front of your app's crash handler and always passes every crash on to it, so Crashlytics, Sentry and Android's own crash handling behave as before. A crash is saved only when the first non-platform frame of its stack trace is ComRaid's, so a crash in your own code, even inside a listener ComRaid called, is never saved. The next time the app starts it is reported as a `crash_<area>` failure, with the error type, the SDK version, the Android version and the phone maker and model. No message, stack trace or class name from your app is included. It follows the same failure-reporting and consent settings as the other diagnostics, so nothing is saved or sent when they are off. A crash left by an older SDK version is dropped.

### Known limitation

- `ComRaid.presentNotification` rebuilds a push from `RemoteMessageEvent`, which does not carry the style, so a Data-only push drawn that way uses the `top` style. Pushes shown by the SDK itself are not affected.

## 0.2.0

### Breaking changes

- **Types moved.** Update your imports:

  | Types | New package |
  |---|---|
  | `ComRaidNotification`, `ComRaidScheduleRequest`, `ComRaidScheduleResult`, `SchedulePrecision`, `FallbackPolicy`, `ComRaidTimer`, `TimerState`, `ComRaidCapabilities`, `DeviceProperties`, `ComRaidLiveActivity`, `ComRaidException`, `InAppMessage`, `InAppButton`, `InAppLayout` | `com.comraid.android.models` |
  | `RemoteMessageListener`, `TokenRefreshListener`, `InAppMessageListener`, `InAppMessagePresenter`, `InAppMessageHandle` | `com.comraid.android.listeners` |

  `ComRaid`, `ComRaidConfiguration` and `RemoteMessageEvent` stay in `com.comraid.android`.
- `ComRaidException` is no longer `sealed`. Add an `else` branch to any `when` over it.
- `ComRaidConfiguration` is no longer a `data class`: `copy()` and destructuring are gone. Use `toBuilder()`.
- **Stored subscription is not carried over.** Updating from 0.1.0 registers the device again, so call `login` again.

### Added

- Failure diagnostics: `ComRaidDiagnostics`, with consent, a reporting switch, a log level and a failure listener.
  **Reporting is on by default.** Call `ComRaidDiagnostics.setConsent` or `setReportingEnabled` to change that.
- `ComRaidConfiguration.Builder`.
- `CountdownStyle.RIGHT_SIDE` for `startTimer`: the countdown sits beside the title and body and rests at `00:00`.
- Documentation comments on the public `ComRaid` functions.

### Changed

- The subscription is stored in a file encrypted with an Android Keystore key, in the no-backup folder.
  The deprecated `androidx.security:security-crypto` library is no longer a dependency.
- Cancelling a coroutine that is waiting in `register()` now ends the wait at once. Registration still completes.
- `androidx.work` is now 2.11.2.

### Requirements

- Android 6.0 (API 23) or newer, `compileSdk` 36, Android Gradle Plugin 8.9.1 or newer.
