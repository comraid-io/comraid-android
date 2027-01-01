# ComRaid Android SDK

Native Android SDK for push Subscriptions, remote notification display, delivery ACKs, and local timers. Vocabulary: **Endpoint** / **Subscription**, `external_user_id`, Identity verification **JWT** (`login(..., jwt)`), Contact **Attributes**, Subscription **Properties**. Install from JitPack: see [Publishing](#publishing).

Canonical docs (install, getting started, method reference): [docs.comraid.io/sdks/android](https://docs.comraid.io/sdks/android).

The SDK collects Subscription / Contact **Properties** automatically on `register` and on
each eligible app foreground, and calls `POST /mobile/subscriptions/{id}/session`
(debounced ~30 minutes since last background). There is **no** public `session` method —
hosts do not call it. Use `setDeviceProperties` only to override auto-collected fields.

## Setup

1. Add the library and **Firebase Messaging** (the host app owns the Firebase project).
2. Configure early in `Application.onCreate` with a publishable App ID (`cr_app_…`). Channels are created here **before** permission / token acquisition (Android 13+).

```kotlin
ComRaid.configure(
  applicationContext,
  ComRaidConfiguration(
    appId = "cr_app_your_id",
    // apiBaseUrl = "http://10.0.2.2:8080", // optional; default https://api.comraid.io
    smallIconResourceId = R.drawable.ic_notification,
  ),
)

val caps = ComRaid.capabilities(applicationContext)
// caps.notificationsEnabled, caps.exactAlarmsAvailable
```

Declare `com.comraid.android.internal.ComraidMessagingService` (or a subclass) in the host manifest for FCM token rotation (`onPushTokenRefresh`), remote display (including action buttons), and durable delivered/opened ACKs.

## Method reference

Grouped by lifecycle. Depth B: signature, purpose, parameters, returns. Examples are clustered per group (not every method).

### Configure

#### `configure(context: Context, configuration: ComRaidConfiguration)`

Stores App ID / API base URL, creates the default channel, starts a background sync of category channels, and prepares the runtime. Call once from `Application.onCreate` before permission, register, schedule, or ACKs. No network I/O runs on the calling thread.

| Parameter | Type | Description |
|-----------|------|-------------|
| `context` | `Context` | Any context; the SDK keeps `applicationContext`. |
| `configuration` | `ComRaidConfiguration` | `appId` (`cr_app_…`), optional `apiBaseUrl`, channel defaults, `smallIconResourceId`, optional `accentColor`. |

**Returns:** `Unit`. Throws if `appId` is blank.

`ComRaidConfiguration` can be created with its constructor (as above) or with `ComRaidConfiguration.Builder`. It is deliberately not a `data class` (no `copy` / `componentN`), so new options can be added without breaking your code; use `toBuilder()` to derive a changed copy:

```kotlin
val configuration = ComRaidConfiguration.Builder("cr_app_your_id", R.drawable.ic_notification)
  .displayForegroundNotifications(true)
  .accentColor(0xFF3366FF.toInt())
  .build()
ComRaid.configure(applicationContext, configuration)
```

#### `capabilities(context: Context): ComRaidCapabilities`

Local capability probe (no network): whether notifications are enabled and whether exact alarms are available on this device / OS version.

| Parameter | Type | Description |
|-----------|------|-------------|
| `context` | `Context` | Used for `AlarmManager` and notification permission / settings. |

**Returns:** `ComRaidCapabilities(notificationsEnabled, exactAlarmsAvailable)`.

### Identity

#### `requestPermission(activity: Activity, onResult: (granted: Boolean) -> Unit)`

Requests `POST_NOTIFICATIONS` when needed (Android 13+), then registers a Subscription if granted. Configure only stores settings; token fetch + register run on the SDK executor. `onResult` is always delivered on the main thread after register completes when permission is granted (`true` on success, `false` if register fails) so hosts never hang.

| Parameter | Type | Description |
|-----------|------|-------------|
| `activity` | `Activity` | Host activity for the system permission dialog. |
| `onResult` | `(Boolean) -> Unit` | Invoked on the main thread with whether permission was granted and register succeeded. |

Calling it again while the system prompt is on screen does not start a second prompt: every caller gets the same answer.

**Returns:** `Unit`. Requires prior `configure`.

#### `requestPermission(onResult: (granted: Boolean) -> Unit)`

Same as above for a host that asks before any screen is showing, for example at app start. If no Activity is on screen yet, the SDK waits and asks as soon as one appears, so the prompt is not lost. `onResult` is not called until then. Your Activity must still forward `onRequestPermissionsResult`.

| Parameter | Type | Description |
|-----------|------|-------------|
| `onResult` | `(Boolean) -> Unit` | Invoked on the main thread with whether permission was granted and register succeeded. |

**Returns:** `Unit`. Requires prior `configure`.

#### `onRequestPermissionsResult(requestCode: Int, grantResults: IntArray)`

Forward `Activity.onRequestPermissionsResult` for `requestPermission`. On grant, register runs on the SDK executor; the permission callback runs on the main thread after register completes.

| Parameter | Type | Description |
|-----------|------|-------------|
| `requestCode` | `Int` | Must match the SDK’s permission request. |
| `grantResults` | `IntArray` | System grant results. |

**Returns:** `Unit`.

#### `register(onComplete: (Result<Unit>) -> Unit)`

Fetches the FCM token and registers (or refreshes) a Subscription on the SDK executor. Returns immediately; `onComplete` is delivered on the main thread. Call after notification permission is granted, or use `requestPermission`. When a Subscription credential is already persisted (encrypted SharedPreferences), it is sent as `subscription_credential` so a repeat register keeps the same Subscription and Contact.

| Parameter | Type | Description |
|-----------|------|-------------|
| `onComplete` | `(Result<Unit>) -> Unit` | Success or `ComRaidException` / other failure. |

**Returns:** `Unit`. Requires prior `configure`.

#### `suspend register()`

Coroutine variant of `register`. Suspends until registration completes; work still runs on the SDK executor.

**Returns:** `Unit`. Throws `ComRaidException.NotConfigured` / `ApiError`.

#### `registerBlocking()`

Worker-thread-only blocking register. Throws `IllegalStateException` if called on the main thread. Prefer the callback or suspend `register` APIs.

**Returns:** `Unit`. Throws `ComRaidException.NotConfigured` / `ApiError` / `IllegalStateException`.

#### `onPushTokenRefresh()`

Handles FCM token rotation. Prefer replace-token when a Subscription credential exists; otherwise register. Prefer letting `ComraidMessagingService` call this; invoke manually only if you own the messaging service.

**Returns:** `Unit`. Requires prior `configure`.

#### `getToken(): String`

Returns the Provider push token (FCM). Not a ComRaid Endpoint / Subscription id.

**Returns:** FCM registration token. Requires prior `configure`.

#### `getInitialNotification(): RemoteMessageEvent?`

Returns the notification tap that cold-started the app, if any. Cleared after the first read.

**Returns:** `RemoteMessageEvent?`.

#### `consumeLaunchIntent(intent: Intent?, coldStart: Boolean = false): RemoteMessageEvent?`

Reads `cr_*` extras from a system-tray / launcher launch intent, records opened, and surfaces open listeners / initial notification.

| Parameter | Type | Description |
|-----------|------|-------------|
| `intent` | `Intent?` | Host Activity launch intent. |
| `coldStart` | `Boolean` | When true, stash for [getInitialNotification]. |

**Returns:** Parsed event, or null when no ComRaid payload is present.

#### `presentNotification(event: RemoteMessageEvent)` / `presentNotification(data: Map<String, String>)`

Posts a local tray item from title/body/actions (optional Data-only promotion). Body/action taps auto-ACK opened (with `actionId` for actions). Data-only Notifications are never auto-drawn on receive — call this when the app wants shade UI. Presentation fields travel on the event (`imageUrl`, `subtitle`, `sound`, `badge`, `threadId`, `androidChannelId`, `priority`), so either form keeps them. Android trays never draw `subtitle`; on Android 8+ the category channel decides sound and importance (ADR 0012).

**Returns:** `Unit`. Requires prior `configure` (or persisted SdkConfigStore).

#### `removeNotification(id: String)`

Removes a shown push from the notification shade. `id` is the receive event's `deliveryId`. Does nothing when that Delivery is not showing (including when a newer push with the same `threadId` replaced it). Test sends have no delivery id. For Local notifications use `cancel`.

**Returns:** `Unit`. Requires prior `configure`.

#### `addForegroundMessageListener(listener: RemoteMessageListener)`

Runs only while the app is open. Once you add it, you decide what to show: call `presentNotification`, show your own UI, or do nothing. `ComRaidConfiguration.displayForegroundNotifications` overrides that:

| `displayForegroundNotifications` | No foreground listener | With a foreground listener |
|---|---|---|
| Not set (`null`, default) | Shows | Your listener decides |
| `true` | Shows | Shows, and your listener runs |
| `false` | Hidden | Hidden, and your listener runs |

- `presentNotification` and Local notifications show whatever the setting is. Showing the same Delivery twice leaves one Notification.
- A Data-only Notification never shows by itself. It reaches your listener, which can show it.
- A Notification your listener ignores still counts as Delivered. If you show your own UI, report a tap with `acknowledgeOpened`.
- Removing your last foreground listener brings automatic display back.
- Pushes that arrive while the app is closed or in the background are not affected.

SDK wrappers pass `isHandler = false` for a listener that only forwards events.

**Returns:** `Unit`. Remove it with `removeForegroundMessageListener`.

#### `setBackgroundHandlerRegistered(registered: Boolean)`

Records that a JS background message handler is registered (React Native). Does not change ACK behavior; receive never auto-opens.

**Returns:** `Unit`.

#### `login(externalUserId: String, jwt: String? = null)`

Binds the current Subscription to a known Contact (`external_user_id`). Optional Identity verification JWT from your backend. Persists the External user ID with the Subscription id and credential so `setAttributes` works after an app restart.

If your server detached this device (`DELETE /contacts/{external_user_id}/endpoints` or `DELETE /endpoints/{endpoint_id}`), the SDK registers a fresh Subscription and tries the login once more.

| Parameter | Type | Description |
|-----------|------|-------------|
| `externalUserId` | `String` | Non-blank External user ID. |
| `jwt` | `String?` | Optional verification token (`jwt` field). |

**Returns:** `Unit`. Throws `NotConfigured`, `NotReady`, or `ApiError`.

#### `logout()`

Makes the Subscription **Inactive** and clears its server credential. Clears the persisted Subscription id, credential, and External user ID, then immediately registers a fresh Subscription on a new Anonymous contact. Mobile routes refuse the old row with `401 unauthorized` or `409 subscription_inactive`. Also works when your server already detached this device.

**Returns:** `Unit`.

#### `optOut()`

Opt the Subscription out of the push Channel (`channel: push`).

**Returns:** `Unit`. Requires a registered Subscription.

#### `optIn()`

Opt the Subscription back into the push Channel (`channel: push`).

**Returns:** `Unit`. Requires a registered Subscription.

```kotlin
ComRaid.requestPermission(activity) { granted -> /* … */ }
// or when permission is already granted:
ComRaid.register { result -> result.getOrThrow() }
// suspend { ComRaid.register() }

ComRaid.login("user_123")
ComRaid.login("user_123", jwt = jwtFromYourBackend)
ComRaid.logout()
ComRaid.optOut()
ComRaid.optIn()
```

### Properties and Attributes

#### Automatic Properties and sessions

On `register` and on each eligible foreground the SDK sends:

| Field | Source |
|-------|--------|
| `app_version` | Host app `versionName` |
| `sdk_version` | ComRaid Android library version |
| `device.os` / `device.os_version` / `device.model` | Android OS + `Build.MODEL` |
| `locale` / `language` / `country` | Device locale / region |
| `timezone` | IANA id from the device timezone |

Foreground session POSTs are debounced (~30 minutes since last background) so brief
backgrounding does not inflate `session_count`.

If your server detached this device, the next session call registers a fresh anonymous Subscription. The
previous user is not logged back in: call `login` again when someone signs in to your app.

#### `setDeviceProperties(properties: DeviceProperties)`

Optional overrides for automatically collected Properties on the next register / token /
session call. Null fields keep the auto-collected value.

| Parameter | Type | Description |
|-----------|------|-------------|
| `properties` | `DeviceProperties` | Optional overrides (`appVersion`, `sdkVersion`, `model`, `os`, `osVersion`, `locale`, `timezone`, `language`, `country`, `extras`). |

**Returns:** `Unit`.

#### `setAttributes(attributes: Map<String, Any?>)`

Upsert Contact Attributes for the logged-in Contact (`PUT /mobile/subscriptions/{id}/attributes`).

| Parameter | Type | Description |
|-----------|------|-------------|
| `attributes` | `Map<String, Any?>` | Attribute map (e.g. `plan` → `premium`). Empty map is a successful empty update. A `null` value removes that Attribute. |

**Returns:** `Unit`. Throws `NotReady` if not logged in.

```kotlin
ComRaid.setDeviceProperties(
  DeviceProperties(appVersion = "1.2.0", model = "Pixel 8"),
)
// overrides hitchhike on the next register / token / session

ComRaid.login("user_123")
ComRaid.setAttributes(mapOf("plan" to "premium"))
```

### Delivery ACKs

Remote messages enqueue durable delivered/opened ACKs (persisted SharedPreferences queue with Retry-After / backoff). Flush works from the messaging service without a foreground `ComRaid` singleton as long as `configure` has run at least once on the device.

#### `acknowledgeDelivered(deliveryId: String, attributionToken: String): Boolean`

Enqueue a delivered ACK and flush it on the SDK's background thread (safe from any thread).

| Parameter | Type | Description |
|-----------|------|-------------|
| `deliveryId` | `String` | Delivery id from the push payload. |
| `attributionToken` | `String` | Attribution token from the push payload. |

**Returns:** `false` when either id is blank; otherwise `true` once the ACK is queued.

#### `acknowledgeOpened(deliveryId: String, attributionToken: String, actionId: String? = null): Boolean`

Enqueue an opened ACK (optional action button id) and flush it on the SDK's background thread.

| Parameter | Type | Description |
|-----------|------|-------------|
| `deliveryId` | `String` | Delivery id from the push payload. |
| `attributionToken` | `String` | Attribution token from the push payload. |
| `actionId` | `String?` | Optional action button id. |

**Returns:** `false` when either id is blank; otherwise `true` once the ACK is queued.

#### `flushAcks()`

Flush any durable ACK backlog on the SDK's background thread (safe to call from `Application.onCreate`). Notification taps and actions flush the same way.

**Returns:** `Unit`. No-op if not configured.

```kotlin
ComRaid.acknowledgeDelivered(deliveryId, attributionToken)
ComRaid.acknowledgeOpened(deliveryId, attributionToken, actionId = "accept")
ComRaid.flushAcks()
```

### In-app messages

In-app messages are shown inside your app: a modal, a banner at the top or bottom, or a full-screen layout, with up to two buttons. They need no notification permission. The SDK fetches eligible messages every time the app comes to the foreground, shows at most one per foreground once an Activity is on screen, and reports impressions, clicks and dismissals for you. Each Contact sees a message once. You can opt a Contact out separately from push.

You route deep links yourself: when a button is tapped the SDK reports the click and closes the message, and your listener receives the button (including its `deepLink`). The SDK never opens a link. To draw the message yourself, set a presenter.

```kotlin
ComRaid.addInAppMessageListener(object : InAppMessageListener {
  override fun didClick(message: InAppMessage, button: InAppButton) {
    button.deepLink?.let { router.open(it) }
  }
})
```

#### `setInAppMessagePresenter(presenter: InAppMessagePresenter?)`

Draw In-app messages yourself. While a presenter is set the SDK draws nothing: `present(message, handle, triggers)` is called instead, and you report what happened through the handle. Pass `null` to return to the SDK layouts. May be called before `configure`.

| Handle method | Meaning |
|---------------|---------|
| `impression()` | The message is on screen. Recorded once. |
| `clicked(buttonId)` | The user tapped that button. Unknown ids are ignored. |
| `dismissed()` | The user closed it. Recorded once. If a button was tapped first, the click is the outcome: listeners still see the message close, but no dismissal is recorded. |

A Dashboard Test send reaches the presenter too (`message.isTest`); the handle makes no ACKs for it. If your presenter throws, the message is not consumed and is offered again later.

#### `addInAppMessageListener(listener: InAppMessageListener)`

Observe `willDisplay`, `didDisplay`, `willDismiss`, `didDismiss` and `didClick(message, button)`. A listener only observes: it cannot change or suppress a message. Every method has a no-op default.

#### `removeInAppMessageListener(listener: InAppMessageListener)`

Stop observing.

#### `addTrigger(key: String, value: String)`

Set a local trigger. Triggers stay on the device and are passed to your presenter. They do not yet decide which message is shown: ComRaid messages carry no trigger rules.

#### `addTriggers(triggers: Map<String, String>)`

Set several triggers at once.

#### `removeTrigger(key: String)`

Remove one trigger.

#### `clearTriggers()`

Remove all triggers.

#### `getTriggers(): Map<String, String>`

The triggers currently set.

#### `setInAppMessagesPaused(paused: Boolean)`

Pause or resume showing In-app messages on this device. A message waits while paused and shows after you resume.

#### `isInAppMessagesPaused(): Boolean`

Whether showing is paused.

#### `optOutInApp()`

Opt this Contact out of In-app messages. This is the `in_app` channel and is independent of push `optOut()`. Cached messages stop showing at once. Like `optOut()`, call it from a background thread.

#### `optInInApp()`

Opt this Contact back in. Call it from a background thread.

### Live updates

A Live activity puts one thing in the notification shade that changes for hours: a delivery, a ride, a score. On Android it is a **live update**: an ongoing notification that the SDK draws and updates in place. Your server starts and updates it through the ComRaid API (`POST /activities`, `POST /activities/{activity_id}/updates`); there is nothing to build in your app and no method to call to show it. This is also why the React Native `ComRaid.startActivity` (the iPhone generic activity) is iPhone-only: an Android live update is always started by your server.

- **Receiving:** live updates arrive as FCM data messages through `ComraidMessagingService`. If you extend it or use your own `FirebaseMessagingService`, call `super.onMessageReceived(message)` so the SDK sees them. They are never delivered to your receive listeners as ordinary messages.
- **Drawing:** one ongoing notification per `activity_id`, on the SDK's own **Live updates** channel (low importance, so updates do not ring). It shows the title, body, a progress bar when `progress` is sent, and `status_text`. Tapping it opens your app.
- **Android 16 and later:** it uses the platform progress style, shows the status text as the status chip, and asks to be promoted to a live update. Promotion is up to the system and the user's per-app setting. Below Android 16 it is a plain ongoing notification with a progress bar.
- **Permission:** it needs the same notification permission as any notification (`POST_NOTIFICATIONS` on Android 13 and later). With it denied or notifications turned off, nothing is drawn.
- **Ending:** when your server ends the activity, a final title and body (if sent) stay as a normal notification the user can clear, gone after 10 minutes; with none, the notification is removed. An ongoing live update also clears itself after 8 hours, the longest an activity can run.
- **Swiping it away:** the SDK stops drawing that activity on this device (later updates for it are ignored) and tells ComRaid, so the server stops sending updates to this device. The activity goes on for the Contact's other devices.

#### `liveActivities(): List<ComRaidLiveActivity>`

The Live activities showing on this device as ongoing live updates, as `ComRaidLiveActivity(id, type)`. A finished activity (only its final state is left) is not listed. Empty before `configure`.

#### `endLiveActivity(activityId: String): Boolean`

End a showing Live activity from your app. It disappears at once and stays off this device; ComRaid is told it ended here, in the background. Returns `false` when it is not showing. The activity itself goes on for the Contact's other devices until your server ends it.

### Countdown and Pinned notifications

Both are one-shot options on a notification: they cannot be updated after sending (use a Live activity for that).

- **Countdown:** a live countdown to an end moment; the notification is removed at zero. Pushes set it with `content.push.countdown`. A push that arrives after the end is acknowledged delivered but not shown. Android 6 shows no ticking time.
- **Pinned:** ongoing until it is tapped (body or action button), its time limit passes (default 8 hours, at most 24) or your app removes it. Best effort: Android 14 and later let the user swipe it away in most cases, and the SDK does not post it again. Pushes set it with `content.push.pinned`.
- **Combined:** the countdown end replaces the pinned limit.
- **Receive events:** `RemoteMessageEvent.countdownEndsAt` and `pinnedUntil` (`Long?`, Unix epoch milliseconds). Data-only Notifications apply them when you call `presentNotification`.
- **Local notifications:** `ComRaidNotification(pinned = true, pinnedDurationMillis = …)` and `startTimer(..., showCountdown = true)`. Local countdowns and Pinned notifications survive reboot.

```kotlin
ComRaid.startTimer(
  ComRaidNotification(id = "tea", title = "Tea", body = "Ready"),
  durationMillis = 5 * 60_000L,
  showCountdown = true,
)
ComRaid.schedule(
  ComRaidScheduleRequest(
    notification = ComRaidNotification(id = "ride", title = "Driver waiting", body = "Gate 3", pinned = true),
    triggerAtMillis = System.currentTimeMillis() + 1_000L,
  ),
)
ComRaid.cancel("ride")                // Local notification, pending or shown
ComRaid.removeNotification(deliveryId) // shown push
```

### Local schedule and timers

Exact alarms are opt-in: the host must declare the applicable exact-alarm permission, satisfy store policy, and obtain system access. ComRaid defaults to inexact alarms and never adds an exact-alarm permission to the library manifest. Boot restoration needs `ComRaid.configure` from `Application.onCreate` before the boot receiver can restore schedules.

#### `presentLocalNotification(notification: ComRaidNotification)`

Posts a Local notification immediately. Reusing `id` replaces any shown Local notification with that id and cancels a pending schedule for the same id. `actions` (at most 3, unique non-blank `id`/`text`, optional drawable `icon`), `sound`, and `channelId` work here and on `schedule`; omitted `sound` / `channelId` fall back to the SDK defaults. Body and action taps emit the opened listener / `getInitialNotification` with `title`, `body`, `data`, and `actionId`, and never send a remote opened ACK.

| Parameter | Type | Description |
|-----------|------|-------------|
| `notification` | `ComRaidNotification` | Local tray content. `id`, `title`, and `body` must be non-blank. |

**Returns:** `Unit`. Throws `NotConfigured` or `InvalidSchedule`.

#### `schedule(request: ComRaidScheduleRequest): ComRaidScheduleResult`

Schedule a local notification at an absolute trigger time.

| Parameter | Type | Description |
|-----------|------|-------------|
| `request` | `ComRaidScheduleRequest` | `notification` (`id`/`title`/`body` required; optional `actions`, `sound`, `channelId`, `pinned` with `pinnedDurationMillis`, counted from when it is shown), `triggerAtMillis` (must be in the future), `precision`, `fallbackPolicy`. |

**Returns:** `ComRaidScheduleResult` (`id`, requested/applied precision, trigger, optional `fallbackReason`). Throws `NotConfigured`, `InvalidSchedule`, or `ExactAlarmUnavailable`.

#### `startTimer(notification: ComRaidNotification, durationMillis: Long, precision: SchedulePrecision = INEXACT, fallbackPolicy: FallbackPolicy = FAIL, showCountdown: Boolean = false): ComRaidScheduleResult`

Starts a countdown timer that fires a Local notification when complete. Persists timer state
(`RUNNING`) so pause/resume/list and reboot restore work like iOS.

| Parameter | Type | Description |
|-----------|------|-------------|
| `notification` | `ComRaidNotification` | Local tray content (`id`, `title`, `body`, …). |
| `durationMillis` | `Long` | Must be positive. |
| `precision` | `SchedulePrecision` | `INEXACT` (default) or `EXACT`. |
| `fallbackPolicy` | `FallbackPolicy` | `FAIL` (default) or `USE_INEXACT` when exact is unavailable. |
| `showCountdown` | `Boolean` | Default `false`. Shows a live countdown (with the notification's title and body) while the timer runs; the finished notification replaces it. Pause and cancel remove it, resume shows it again. |

**Returns:** `ComRaidScheduleResult`. Throws `InvalidSchedule` if duration ≤ 0, if a countdown is over 24 hours, or if `pinnedDurationMillis` of a pinned notification is not between 1 ms and 24 hours.

#### `pauseTimer(id: String): ComRaidTimer`

Pauses a running timer, removes any showing countdown, clears its pending system alarm, and stores remaining duration.

| Parameter | Type | Description |
|-----------|------|-------------|
| `id` | `String` | Timer / notification id. |

**Returns:** `ComRaidTimer` (`PAUSED`). Throws `TimerNotFound` / `TimerNotPaused`.

#### `resumeTimer(id: String): ComRaidTimer`

Resumes a paused timer from remaining duration (re-arms the alarm).

| Parameter | Type | Description |
|-----------|------|-------------|
| `id` | `String` | Timer / notification id. |

**Returns:** `ComRaidTimer` (`RUNNING`). Throws `TimerNotFound` / `TimerNotPaused`.

#### `cancelTimer(id: String)`

Cancels a timer and removes its pending schedule and any showing countdown.

| Parameter | Type | Description |
|-----------|------|-------------|
| `id` | `String` | Timer / notification id. |

**Returns:** `Unit`.

#### `timers(): List<ComRaidTimer>`

Lists persisted timers (`RUNNING`, `PAUSED`, `CANCELLED`, `COMPLETED`).

**Returns:** `List<ComRaidTimer>`. Throws `NotConfigured` if timer store is unavailable.

#### `cancel(id: String)`

Cancel a pending local schedule by notification id and remove it from the durable store. Also removes the Local notification (or countdown) if it is already showing.
If a matching timer exists, marks it `CANCELLED` (same as iOS `cancel`).

| Parameter | Type | Description |
|-----------|------|-------------|
| `id` | `String` | `ComRaidNotification.id` / schedule id. |

**Returns:** `Unit`.

#### `pendingSchedules(): List<ComRaidScheduleRequest>`

List durable pending local schedules.

**Returns:** `List<ComRaidScheduleRequest>`. Throws `NotConfigured` if schedule store is unavailable.

```kotlin
val result = ComRaid.startTimer(
  notification = ComRaidNotification(
    id = "focus-1",
    title = "Focus complete",
    body = "Your timer has finished.",
  ),
  durationMillis = 25 * 60 * 1000L,
)
ComRaid.pauseTimer("focus-1")
ComRaid.resumeTimer("focus-1")
val allTimers = ComRaid.timers()
ComRaid.cancelTimer("focus-1")

ComRaid.presentLocalNotification(
  ComRaidNotification(
    id = "quiz-1",
    title = "Ready",
    body = "Start the quiz",
    actions = listOf(ComRaidNotificationAction(id = "START_QUIZ", text = "Start Quiz")),
  ),
)
ComRaid.schedule(
  ComRaidScheduleRequest(
    notification = ComRaidNotification(id = "promo-1", title = "Reminder", body = "Tonight"),
    triggerAtMillis = System.currentTimeMillis() + 3_600_000L,
  ),
)
ComRaid.cancel("promo-1")
val pending = ComRaid.pendingSchedules()
```

## Deep links and rich fields

API `content.push.deep_link` arrives in FCM data as `cr_deep_link`. On notification open, the SDK opens your launch activity and surfaces `deepLink` on the opened listener / `getInitialNotification`. The SDK does **not** fire `ACTION_VIEW` or route for you — navigate in the host.

- When FCM includes a system `notification` block, Android applies sound / tag / notification count from the provider; read `RemoteMessageEvent.deepLink` (or `cr_deep_link` on the payload) on open for in-app navigation.
- When the SDK builds the tray notification (data-first payloads or action buttons), the trampoline still brings your app forward and delivers the same `deepLink` on the opened event.

When the SDK draws the notification (action buttons, or the app is in the foreground) it applies:

| Field | Android behaviour |
|-------|-------------------|
| `image_url` | Downloaded (≤ 5 MB, 10 s timeout) and shown as an expanded picture and large icon. |
| `body` | Expandable long text when there is no image. |
| `actions[].icon` | Name of a drawable in your app (`res/drawable`); unknown names give a text-only button. |
| `thread_id` | Notification tag: a newer push in the same thread replaces the older one. |
| `badge` | Notification count (`setNumber`). |
| `sound` / category `android_sound` | Name of a sound in your app's `res/raw` (`chime` or `chime.wav`). On Android 8+ the channel's sound plays, so set sounds on the category; Android fixes a channel's sound when the channel is first created. |
| `priority` | Android 7 and older only; on 8+ the category's importance decides. |
| `ComRaidConfiguration.accentColor` | Tint for the small icon and action buttons. |

If a push names a category channel this device hasn't created yet, the SDK syncs categories once more and otherwise posts on the default channel, so the notification is never dropped. `subtitle` is iOS-only and ignored on Android.

## Models

| Type | Role |
|------|------|
| `ComRaidConfiguration` / `ComRaidConfiguration.Builder` | App ID, API base URL, default channel, small icon, accent colour; constructor or builder (not a `data class`). |
| `RemoteMessageEvent` | Receive / open event: `messageId`, `deliveryId`, `attributionToken`, `title`, `body`, sender-only `data`, `deepLink`, `actions`, `actionId`, plus presentation fields `imageUrl`, `subtitle`, `sound`, `badge`, `threadId`, `androidChannelId`, and always-present `priority` (`"high"` \| `"normal"`). `subtitle` is exposed for parity and never drawn on Android trays. |
| `RemoteMessageAction` | Action button (`id`, `text`, optional `icon` drawable name). |
| `ComRaidNotification` | Local notification content (`id`, `title`, `body`, optional `channelId` / `data` / `actions` / `sound` / `pinned`). `channelId` is the Android notification channel. |
| `ComRaidNotificationAction` | Action button on a Local notification (`id`, `text`, optional drawable `icon`). |
| `ComRaidScheduleRequest` / `ComRaidScheduleResult` | Local schedule input / outcome. |
| `SchedulePrecision` / `FallbackPolicy` | Exact vs inexact; fail vs fall back. |
| `ComRaidCapabilities` | `notificationsEnabled`, `exactAlarmsAvailable`. |
| `DeviceProperties` | Overrides for auto-collected Properties on register / token / session. |
| `InAppMessage` | An In-app message: `id`, `layout`, `title`, `body`, `imageUrl`, `buttons`, display window (`startAtMillis`, `endAtMillis`) and `isTest`. |
| `InAppButton` | `id`, `label` and optional `deepLink` (your app routes it). |
| `InAppLayout` | `MODAL`, `BANNER_TOP`, `BANNER_BOTTOM`, `FULLSCREEN`. |
| `InAppMessageHandle` / `InAppMessagePresenter` / `InAppMessageListener` | Report outcomes, draw messages yourself, observe messages. |
| `ComRaidConsent` / `ComRaidLogLevel` | Diagnostics consent and logcat verbosity (extensible constants). |
| `ComRaidFailureListener` / `ComRaidFailureEvent` / `ComRaidListenerToken` | Local failure callback, its event, and the handle to unregister it. |

## Errors

`ComRaidException` (extends `IllegalStateException`). It is **not** `sealed`: new error kinds can be added in minor releases, so always end a `when` over it with an `else` branch.

```kotlin
when (error) {
  is ComRaidException.NotConfigured -> { /* call configure first */ }
  is ComRaidException.ApiError -> { /* network / server / FCM token failure */ }
  else -> { /* any other or future kind */ }
}
```

| Type | When |
|------|------|
| `NotConfigured` | Public API called before `configure` (or schedule/timer store unavailable). |
| `NotReady` | No Subscription credential, or Attributes without Login. |
| `InvalidSchedule` | Bad trigger / duration. |
| `ExactAlarmUnavailable` | Exact precision requested with `FallbackPolicy.FAIL` and no exact-alarm access. |
| `TimerNotFound` | Unknown timer id. |
| `TimerNotPaused` | Pause/resume state mismatch. |
| `ApiError` | Mobile HTTP / FCM token failure. |

## Diagnostics

The SDK counts how often its own operations succeed or fail so problems that only show up on some devices, OS versions or networks can be found and fixed. It never reads anything from your app, installs no crash handler or `Thread.setDefaultUncaughtExceptionHandler`, and bundles no third-party monitoring library.

**What is collected** (full list: [docs.comraid.io/reference/sdk-diagnostics](https://docs.comraid.io/reference/sdk-diagnostics)):

- Per operation (`register`, `session`, `token_refresh`, `push_receive`, `push_display`, `ack_send`, `in_app_fetch`, `local_restore`, `storage_recovery`) and hour: attempts, successes, failures. Only the **final** outcome counts; a retry that later succeeds is one success.
- Per distinct failure: operation, error class (`network`, `timeout`, `http_client`, `http_server`, `rate_limited`, `auth`, `parse`, `storage`, `platform`, `invalid_state`, `unknown`), HTTP status when there is one, first / last seen, count.
- Dimensions: SDK version, Android version, device manufacturer and model, your app version.
- Identified by your publishable App ID (the `X-ComRaid-App-Id` header); every request also carries `User-Agent: ComRaid-Android/<version>` and `X-ComRaid-SDK: android/<version>`.

**Never collected:** push tokens, Subscription credentials, JWTs, External user IDs, device or install ids, message content, exception messages or stack traces, your app's package name or any data from your code. Reports go to `POST /mobile/diagnostics` and are capped per device (200 failure records and 50 batches per day).

#### `ComRaidDiagnostics`

All methods are safe from any thread (and from a process FCM started without `configure`) and never throw.

| Method | Purpose |
|--------|---------|
| `setConsent(context, state: ComRaidConsent)` / `getConsent(context)` | `GRANTED` (default): collect and send. `PENDING`: collect and keep on the device, send nothing. `NOT_GRANTED`: collect nothing and wipe what is stored. Persisted; applies immediately. |
| `setReportingEnabled(context, enabled: Boolean)` / `isReportingEnabled(context)` | Master switch for off-device reporting (default `true`). Turning it off also wipes stored data. |
| `setLogLevel(level: ComRaidLogLevel)` | logcat verbosity: `NONE`, `ERROR`, `WARN` (default), `INFO`, `DEBUG`. Tokens, credentials and payloads are never printed. |
| `addFailureListener(listener: ComRaidFailureListener): ComRaidListenerToken` / `removeFailureListener(token)` | Receive every final operation failure locally (regardless of consent or the reporting switch). Called off the calling thread; exceptions you throw are swallowed. |

```kotlin
ComRaidDiagnostics.setConsent(applicationContext, ComRaidConsent.PENDING) // until your consent dialog
ComRaidDiagnostics.setLogLevel(ComRaidLogLevel.DEBUG)

val token = ComRaidDiagnostics.addFailureListener { event: ComRaidFailureEvent ->
  Log.w("app", "${event.operation} failed: ${event.errorClass} ${event.httpStatus}")
}
// later: ComRaidDiagnostics.removeFailureListener(token)
```

`ComRaidFailureEvent` carries `operation`, `errorClass`, `httpStatus` (nullable), `timestampMs` and `sdkVersion`; no message, stack trace or identifier. `ComRaidConsent` and `ComRaidLogLevel` are extensible classes with constants (not enums), so do not rely on an exhaustive `when`; always add `else`. `ComRaidFailureEvent` and `ComRaidListenerToken` cannot be constructed by your code.

## Publishing

Releases are served by [JitPack](https://jitpack.io/#comraid-io/comraid-android), which builds the library from a `v*` Git tag (MIT).

```kotlin
// settings.gradle.kts, inside dependencyResolutionManagement.repositories
maven("https://jitpack.io")

// app/build.gradle.kts, inside dependencies
implementation("com.github.comraid-io:comraid-android:v0.3.0")
```

Local dry-run of the published artifacts:

```bash
./scripts/publish-dry-run.sh
```

## Notes

- Wire field is `external_user_id` (never `external_id`).
- Subscription id, credential, and External user ID persist in a file encrypted with an Android Keystore key, in the no-backup folder, so Android never copies it to another device; after Logout the SDK clears that store and registers a fresh Subscription.
- Package namespace is `com.comraid.android`; never `com.comraide`. Notification, schedule, timer, capability, device property, live activity, In-app message and error types are in `com.comraid.android.models`. Listeners (message, token refresh, in-app message and failure) are in `com.comraid.android.listeners`.
- Your app needs `compileSdk` 36 and Android Gradle Plugin 8.9.1 or newer.
