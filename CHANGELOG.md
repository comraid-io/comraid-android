# Changelog

## Unreleased

### Added

- **Pushed countdowns can use the right-side style.** A push with `cr_countdown_style: right_side` (sent from the Dashboard or API as `content.push.countdown.style`) draws the timer to the right of the title and body and leaves it at `00:00` until it is tapped or swiped away. A pinned one keeps its time limit after zero. The image is not shown with this style. An unknown or missing style is `top`, as before.
- A tap on a pushed right-side countdown is still a push open: the opened report, deep link and action buttons all work, also after the notification has rested at zero or after a reboot.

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
