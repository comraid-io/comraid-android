package com.comraid.android

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.WorkerThread
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.comraid.android.internal.AckKind
import com.comraid.android.internal.AckQueue
import com.comraid.android.internal.AckQueueStore
import com.comraid.android.internal.AndroidDeviceInfoProvider
import com.comraid.android.internal.BackgroundAckHelpers
import com.comraid.android.internal.ComraidNotificationOpenActivity
import com.comraid.android.internal.ComraidScheduler
import com.comraid.android.internal.DeviceInfoProvider
import com.comraid.android.internal.FcmTokenProvider
import com.comraid.android.internal.HttpTransport
import com.comraid.android.internal.LiveUpdateDismissal
import com.comraid.android.internal.LiveUpdateNotifier
import com.comraid.android.internal.LiveUpdateReports
import com.comraid.android.internal.LocalNotifications
import com.comraid.android.internal.MobileApiClient
import com.comraid.android.internal.NotificationChannels
import com.comraid.android.internal.NotificationScheduler
import com.comraid.android.internal.RemoteMessageMapper
import com.comraid.android.internal.RemoteNotificationDisplay
import com.comraid.android.internal.ScheduleStore
import com.comraid.android.internal.SdkConfigStore
import com.comraid.android.internal.SdkExecutors
import com.comraid.android.internal.AckQueueInAppSink
import com.comraid.android.internal.DefaultInAppDisplay
import com.comraid.android.internal.InAppActivityTracker
import com.comraid.android.internal.InAppMessageManager
import com.comraid.android.internal.inAppStateKey
import com.comraid.android.internal.InMemoryJsonBlobStore
import com.comraid.android.internal.JsonBlobStore
import com.comraid.android.internal.PrefsJsonBlobStore
import com.comraid.android.internal.SessionTracker
import com.comraid.android.internal.SharedPreferencesAckQueueStore
import com.comraid.android.internal.SharedPreferencesSubscriptionStore
import com.comraid.android.internal.SubscriptionStore
import com.comraid.android.internal.TimerStore
import com.comraid.android.internal.TokenProvider
import com.comraid.android.internal.TokenRefreshRetry
import com.comraid.android.internal.TokenRefreshScheduler
import com.comraid.android.internal.TokenRefreshState
import com.comraid.android.internal.UrlConnectionHttpTransport
import com.comraid.android.internal.WorkManagerAckFlushScheduler
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.DiagnosticsReporter
import com.comraid.android.internal.diagnostics.Operations
import com.comraid.android.internal.mergeDeviceProperties
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

fun interface RemoteMessageListener {
  fun onRemoteMessage(event: RemoteMessageEvent)
}

fun interface TokenRefreshListener {
  fun onTokenRefresh(token: String)
}

object ComRaid {
  private const val PERMISSION_REQUEST_CODE = 24_601
  private const val MAX_COUNTDOWN_MILLIS = 24 * 60 * 60 * 1000L
  private val lock = Any()
  @Volatile private var runtime: Runtime? = null
  @Volatile private var permissionCallback: ((Boolean) -> Unit)? = null
  @Volatile private var applicationContext: Context? = null
  @Volatile private var initialNotification: RemoteMessageEvent? = null
  @Volatile private var initialNotificationConsumed = false
  @Volatile private var backgroundHandlerRegistered = false
  @Volatile private var clock: () -> Long = { System.currentTimeMillis() }
  @Volatile private var dueNotifierForTests: ((ComRaidNotification, String, Int, Long) -> Unit)? = null
  private val lifecycleRegistered = AtomicBoolean(false)
  private val foregroundMessageListeners = CopyOnWriteArrayList<RemoteMessageListener>()
  private val backgroundMessageListeners = CopyOnWriteArrayList<RemoteMessageListener>()
  private val openedListeners = CopyOnWriteArrayList<RemoteMessageListener>()
  private val tokenRefreshListeners = CopyOnWriteArrayList<TokenRefreshListener>()

  // In-app message registrations live here, not on the manager, so they apply even when the host
  // registers a presenter, listener or trigger before configure(), and survive re-configuring.
  @Volatile private var inAppPresenter: InAppMessagePresenter? = null
  @Volatile private var inAppPaused = false
  private val inAppListeners = CopyOnWriteArrayList<InAppMessageListener>()
  private val inAppTriggers = java.util.concurrent.ConcurrentHashMap<String, String>()
  private val inAppActivityTracker = InAppActivityTracker()

  fun configure(context: Context, configuration: ComRaidConfiguration) {
    validateConfiguration(configuration)
    val appContext = context.applicationContext
    applicationContext = appContext
    SdkConfigStore(appContext).save(configuration)
    NotificationChannels.ensureDefault(appContext, configuration)
    val store = SharedPreferencesSubscriptionStore(appContext)
    val transport = UrlConnectionHttpTransport(configuration.apiBaseUrl)
    val api = MobileApiClient(configuration.appId.trim(), transport)
    // configure runs from Application.onCreate on the main thread; the category fetch is network I/O.
    NotificationChannels.syncCategoriesAsync(appContext, api)
    val tokenProvider = FcmTokenProvider()
    val ackQueue = AckQueue(
      apiBaseUrl = configuration.apiBaseUrl,
      store = SharedPreferencesAckQueueStore(appContext),
      transport = transport,
      flushScheduler = WorkManagerAckFlushScheduler(appContext),
      reporter = Diag.forContext(appContext),
    )
    synchronized(lock) {
      clock = { System.currentTimeMillis() }
      runtime = Runtime(
        configuration = configuration,
        scheduleStore = ScheduleStore(appContext),
        timerStore = TimerStore(appContext),
        scheduler = ComraidScheduler(appContext),
        subscriptionStore = store,
        api = api,
        tokenProvider = tokenProvider,
        ackQueue = ackQueue,
        deviceProperties = null,
        externalUserId = store.externalUserId,
        deviceInfoProvider = AndroidDeviceInfoProvider(appContext),
        sessionTracker = SessionTracker(clock = { System.currentTimeMillis() }),
        inApp = buildInAppManager(
          api = api,
          store = store,
          ackQueue = ackQueue,
          blobStore = PrefsJsonBlobStore(
            appContext,
            "comraid_in_app",
            inAppStateKey(configuration.apiBaseUrl, configuration.appId),
          ),
          clock = { System.currentTimeMillis() },
          runInBackground = { SdkExecutors.worker.execute(it) },
          runOnMain = { SdkExecutors.postMain(it) },
          flush = { ackQueue.flushAsync() },
          reporter = Diag.forContext(appContext),
        ),
      )
    }
    registerProcessLifecycle(appContext)
    ackQueue.flushAsync()
  }

  /**
   * Test seam: configure with injectable HTTP transport, token provider, subscription store,
   * and ACK queue store. Optional schedule/timer stores and scheduler enable Local notification tests.
   */
  internal fun configureForTests(
    configuration: ComRaidConfiguration,
    transport: HttpTransport,
    tokenProvider: TokenProvider,
    subscriptionStore: SubscriptionStore,
    ackQueueStore: AckQueueStore = InMemoryAckQueueStoreForTests(),
    scheduleStore: ScheduleStore? = null,
    timerStore: TimerStore? = null,
    scheduler: NotificationScheduler? = null,
    deviceInfoProvider: DeviceInfoProvider = DeviceInfoProvider { DeviceProperties() },
    clock: () -> Long = { System.currentTimeMillis() },
    context: Context? = null,
  ) {
    validateConfiguration(configuration)
    applicationContext = context?.applicationContext
    val api = MobileApiClient(configuration.appId.trim(), transport)
    val ackQueue = AckQueue(
      apiBaseUrl = configuration.apiBaseUrl,
      store = ackQueueStore,
      transport = transport,
      reporter = Diag.forContext(applicationContext),
    )
    synchronized(lock) {
      this.clock = clock
      runtime = Runtime(
        configuration = configuration,
        scheduleStore = scheduleStore,
        timerStore = timerStore,
        scheduler = scheduler,
        subscriptionStore = subscriptionStore,
        api = api,
        tokenProvider = tokenProvider,
        ackQueue = ackQueue,
        deviceProperties = null,
        externalUserId = subscriptionStore.externalUserId,
        deviceInfoProvider = deviceInfoProvider,
        sessionTracker = SessionTracker(clock = clock),
        // Tests run In-app work inline and flush ACKs explicitly (flushAcks) for determinism.
        inApp = buildInAppManager(
          api = api,
          store = subscriptionStore,
          ackQueue = ackQueue,
          blobStore = InMemoryJsonBlobStore(),
          clock = clock,
          runInBackground = { it() },
          runOnMain = { it() },
          flush = {},
          reporter = Diag.forContext(applicationContext),
        ),
      )
    }
  }

  internal fun resetForTests() {
    synchronized(lock) {
      runtime = null
      permissionCallback = null
      applicationContext = null
      initialNotification = null
      initialNotificationConsumed = false
      backgroundHandlerRegistered = false
      clock = { System.currentTimeMillis() }
      lifecycleRegistered.set(false)
      dueNotifierForTests = null
      foregroundMessageListeners.clear()
      backgroundMessageListeners.clear()
      openedListeners.clear()
      tokenRefreshListeners.clear()
      inAppPresenter = null
      inAppPaused = false
      inAppListeners.clear()
      inAppTriggers.clear()
    }
  }

  /** Test seam: observe overdue notifications shown by restore instead of posting them. */
  internal fun setDueNotifierForTests(notifier: ((ComRaidNotification, String, Int, Long) -> Unit)?) {
    dueNotifierForTests = notifier
  }

  /** Test seam: boot / time-change restore without a Context. */
  internal fun restoreForTests() {
    restoreInternal()
  }

  /** Test seam: simulate process foreground without ProcessLifecycleOwner. */
  internal fun handleAppForegroundForTests() {
    onAppForeground(async = false)
  }

  /** Test seam: simulate process background without ProcessLifecycleOwner. */
  internal fun handleAppBackgroundForTests() {
    onAppBackground()
  }

  /** Test seam: an Activity came on screen (the SDK tracks this itself in production). */
  internal fun handleActivityResumedForTests(activity: android.app.Activity) {
    onActivityResumed(activity)
  }

  /** Test seam: an Activity left the screen. */
  internal fun handleActivityPausedForTests(activity: android.app.Activity) {
    onActivityPaused(activity)
  }

  /**
   * Provider push token (FCM). Not a ComRaid Endpoint / Subscription id.
   */
  fun getToken(): String = requireRuntime().tokenProvider.currentToken()

  fun addForegroundMessageListener(listener: RemoteMessageListener) {
    foregroundMessageListeners.addIfAbsent(listener)
  }

  fun removeForegroundMessageListener(listener: RemoteMessageListener) {
    foregroundMessageListeners.remove(listener)
  }

  fun addBackgroundMessageListener(listener: RemoteMessageListener) {
    backgroundMessageListeners.addIfAbsent(listener)
  }

  fun removeBackgroundMessageListener(listener: RemoteMessageListener) {
    backgroundMessageListeners.remove(listener)
  }

  fun addNotificationOpenedListener(listener: RemoteMessageListener) {
    openedListeners.addIfAbsent(listener)
  }

  fun removeNotificationOpenedListener(listener: RemoteMessageListener) {
    openedListeners.remove(listener)
  }

  fun addTokenRefreshListener(listener: TokenRefreshListener) {
    tokenRefreshListeners.addIfAbsent(listener)
  }

  fun removeTokenRefreshListener(listener: TokenRefreshListener) {
    tokenRefreshListeners.remove(listener)
  }

  /**
   * Cold-start tap payload, if any. Cleared after the first successful read.
   */
  fun getInitialNotification(): RemoteMessageEvent? {
    synchronized(lock) {
      if (initialNotificationConsumed) return null
      val value = initialNotification ?: return null
      initialNotificationConsumed = true
      initialNotification = null
      return value
    }
  }

  /**
   * Consume a host Activity launch [Intent] (system-tray tap with `cr_*` extras).
   * Records opened when attribution is present and surfaces
   * [getInitialNotification] / opened listeners.
   */
  fun consumeLaunchIntent(intent: Intent?, coldStart: Boolean = false): RemoteMessageEvent? {
    if (intent == null) return null
    val data = ComraidNotificationOpenActivity.dataFromIntent(intent) ?: return null
    val actionId = intent.getStringExtra(ComraidNotificationOpenActivity.EXTRA_ACTION_ID)
      ?: intent.getStringExtra(com.comraid.android.internal.ComraidNotificationActionReceiver.EXTRA_ACTION_ID)
    return handleNotificationOpen(data, actionId, coldStart)
  }

  /**
   * Process a notification open (body tap or action button). Enqueues opened ACK and
   * notifies opened listeners / cold-start [getInitialNotification].
   *
   * @param ackContext optional Context for the SharedPreferences ACK queue when the
   *   runtime is not configured yet (notification trampoline before [configure]).
   */
  internal fun handleNotificationOpen(
    data: Map<String, String>,
    actionId: String? = null,
    coldStart: Boolean = false,
    ackContext: Context? = null,
  ): RemoteMessageEvent {
    val trimmedAction = actionId?.takeIf { it.isNotBlank() }
    val event = RemoteMessageMapper.toEvent(data, trimmedAction)
    val queue = runtime?.ackQueue
      ?: (ackContext ?: applicationContext)?.let { BackgroundAckHelpers.from(it)?.queue }
    if (queue != null) {
      queue.enqueueFromPayload(AckKind.OPENED, data, trimmedAction)
      queue.flushAsync()
    }
    if (coldStart) {
      synchronized(lock) {
        if (!initialNotificationConsumed && initialNotification == null) {
          initialNotification = event
        }
      }
    } else {
      synchronized(lock) {
        if (!initialNotificationConsumed && initialNotification == null && openedListeners.isEmpty()) {
          initialNotification = event
        }
      }
    }
    openedListeners.forEach { runCatching { it.onRemoteMessage(event) } }
    return event
  }

  /**
   * Post a local tray item from a received message's title/body/actions (optional promotion).
   * Body/action taps auto ACK opened (with actionId for actions).
   */
  fun presentNotification(event: RemoteMessageEvent) {
    val ctx = applicationContext ?: throw ComRaidException.NotConfigured()
    val configuration = runtime?.configuration
      ?: SdkConfigStore(ctx).load()
      ?: throw ComRaidException.NotConfigured()
    event.title?.takeIf { it.isNotBlank() }
      ?: throw IllegalArgumentException("presentNotification requires a non-blank title")
    val payload = RemoteMessageMapper.toPayload(event)
    NotificationChannels.ensureDefault(ctx, configuration)
    RemoteNotificationDisplay.show(ctx, configuration, payload)
  }

  /**
   * Removes a shown push from the notification shade. [id] is the receive event's `deliveryId`.
   * Does nothing when it is not showing. Test sends have no delivery id. For Local notifications
   * use [cancel].
   */
  fun removeNotification(id: String) {
    val ctx = applicationContext ?: throw ComRaidException.NotConfigured()
    if (id.isBlank()) return
    RemoteNotificationDisplay.remove(ctx, id.trim())
  }

  /**
   * Marks that a JS background message handler is registered (RN Headless path).
   * Receive still never auto-opens; this only gates background event delivery to JS.
   */
  fun setBackgroundHandlerRegistered(registered: Boolean) {
    backgroundHandlerRegistered = registered
  }

  fun isBackgroundHandlerRegistered(): Boolean = backgroundHandlerRegistered

  /** Present from raw FCM-shaped data map (title via `cr_title`). */
  fun presentNotification(data: Map<String, String>) {
    presentNotification(RemoteMessageMapper.toEvent(data))
  }

  internal fun notifyMessageReceived(data: Map<String, String>, appInForeground: Boolean) {
    val event = RemoteMessageMapper.toEvent(data)
    val targets = if (appInForeground) foregroundMessageListeners else backgroundMessageListeners
    targets.forEach { runCatching { it.onRemoteMessage(event) } }
  }

  internal fun notifyNotificationOpened(data: Map<String, String>, actionId: String?) {
    // Activity trampoline already enqueued the opened ACK; only surface listeners / cold stash.
    val event = RemoteMessageMapper.toEvent(data, actionId)
    synchronized(lock) {
      if (!initialNotificationConsumed && initialNotification == null && openedListeners.isEmpty()) {
        // Cold path before JS listeners attach: stash for getInitialNotification.
        initialNotification = event
      }
    }
    openedListeners.forEach { runCatching { it.onRemoteMessage(event) } }
  }

  internal fun notifyTokenRefresh(token: String) {
    if (token.isBlank()) return
    tokenRefreshListeners.forEach { runCatching { it.onTokenRefresh(token) } }
  }

  fun capabilities(context: Context): ComRaidCapabilities {
    val alarmManager = context.getSystemService(AlarmManager::class.java)
    val exactAvailable = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
    val permissionGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    return ComRaidCapabilities(
      notificationsEnabled = permissionGranted && NotificationManagerCompat.from(context).areNotificationsEnabled(),
      exactAlarmsAvailable = exactAvailable,
    )
  }

  /**
   * Requests notification permission when needed, then registers a Subscription if granted.
   * Configure only stores settings; this is when token fetch + register run (on the SDK
   * executor). [onResult] is invoked on the main thread after register completes when
   * permission is granted (`true` on success, `false` if register fails) so hosts never hang.
   * Channels are created in [configure] before this runs (Android 13+ prerequisite).
   */
  fun requestPermission(activity: Activity, onResult: (granted: Boolean) -> Unit) {
    requireRuntime()
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
      ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) ==
      PackageManager.PERMISSION_GRANTED
    ) {
      if (NotificationManagerCompat.from(activity).areNotificationsEnabled()) {
        registerAfterPermissionGrant(onResult)
      } else {
        onResult(false)
      }
      return
    }
    permissionCallback = onResult
    ActivityCompat.requestPermissions(
      activity,
      arrayOf(Manifest.permission.POST_NOTIFICATIONS),
      PERMISSION_REQUEST_CODE,
    )
  }

  /**
   * Forward [Activity.onRequestPermissionsResult] for [requestPermission].
   * On grant, register runs on the SDK executor; [permissionCallback] is invoked on the
   * main thread after register completes (or immediately with false when denied).
   */
  fun onRequestPermissionsResult(
    requestCode: Int,
    grantResults: IntArray,
  ) {
    if (requestCode != PERMISSION_REQUEST_CODE) return
    val callback = permissionCallback ?: return
    permissionCallback = null
    val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
    if (granted) {
      registerAfterPermissionGrant(callback)
    } else {
      callback(false)
    }
  }

  /**
   * Fetches the FCM token and registers (or refreshes) a Subscription on the SDK executor.
   * Returns immediately; [onComplete] is delivered on the main thread.
   * Call after notification permission is granted, or use [requestPermission].
   */
  fun register(onComplete: (Result<Unit>) -> Unit) {
    requireRuntime()
    SdkExecutors.worker.execute {
      val result = runCatching { registerBlockingInternal() }
      SdkExecutors.postMain { onComplete(result) }
    }
  }

  /**
   * Suspends until [register] completes. Safe from any thread; token fetch and network I/O
   * run on the SDK executor. Resumes on the main thread when started from the main thread
   * (callback delivery), or on the thread that runs the completion callback.
   */
  suspend fun register() {
    suspendCoroutine { continuation ->
      register { result ->
        result.fold(
          onSuccess = { continuation.resume(Unit) },
          onFailure = { continuation.resumeWithException(it) },
        )
      }
    }
  }

  /**
   * Blocking register for worker threads (for example a host-owned executor).
   * Prefer [register] with a callback or the suspend overload. Throws if called on the
   * main thread.
   */
  @WorkerThread
  fun registerBlocking() {
    if (SdkExecutors.isMainThread()) {
      throw IllegalStateException(
        "ComRaid.registerBlocking must not be called on the main thread; use register { } or suspend register()",
      )
    }
    registerBlockingInternal()
  }

  /**
   * Handles FCM token rotation. Prefer replace-token when a credential exists; otherwise register.
   */
  fun onPushTokenRefresh() {
    val current = requireRuntime()
    val token = current.tokenProvider.currentToken()
    val subscriptionId = current.subscriptionStore.subscriptionId
    val credential = current.subscriptionStore.credential
    if (subscriptionId != null && credential != null) {
      current.api.replaceToken(subscriptionId, credential, token, resolvedProperties(current))
    } else {
      val result = current.api.register(
        token = token,
        properties = resolvedProperties(current),
        subscriptionCredential = null,
      )
      current.subscriptionStore.save(result.subscriptionId, result.credential)
      current.sessionTracker.markSessionRecorded()
    }
    notifyTokenRefresh(token)
  }

  fun login(externalUserId: String, jwt: String? = null) {
    val current = requireRuntime()
    val (subscriptionId, credential) = requireSubscription(current)
    require(externalUserId.isNotBlank()) { "external_user_id must not be blank" }
    val trimmed = externalUserId.trim()
    current.api.login(subscriptionId, credential, trimmed, jwt)
    current.subscriptionStore.setExternalUserId(trimmed)
    // The Contact may change (an anonymous one merging into a known one): let the server decide again.
    current.inApp.reset()
    synchronized(lock) {
      runtime = runtime?.copy(externalUserId = trimmed)
    }
  }

  fun logout() {
    val current = requireRuntime()
    val (subscriptionId, credential) = requireSubscription(current)
    current.api.logout(subscriptionId, credential)
    current.subscriptionStore.clear()
    // The next user must not see, or acknowledge, the previous user's messages.
    current.inApp.reset()
    synchronized(lock) {
      runtime = runtime?.copy(externalUserId = null)
    }
    // Fresh Subscription after Logout; keep sync semantics of logout().
    registerBlockingInternal()
  }

  /**
   * Live activities showing on this device as ongoing live updates (started by your server through the
   * ComRaid API). Empty before `configure`. A finished activity is not listed.
   */
  fun liveActivities(): List<ComRaidLiveActivity> {
    val context = applicationContext ?: return emptyList()
    return LiveUpdateNotifier.active(context)
  }

  /**
   * End a showing Live activity from the app. It disappears at once and stays off this device (later
   * updates for it are ignored); ComRaid is told it ended here, in the background, so the server stops
   * sending to this device. Returns false when it is not showing. The activity itself goes on for the
   * Contact's other devices until your server ends it.
   */
  fun endLiveActivity(activityId: String): Boolean {
    val context = applicationContext ?: return false
    if (LiveUpdateNotifier.active(context).none { it.id == activityId }) return false
    LiveUpdateNotifier.cancel(context, activityId)
    LiveUpdateDismissal.remember(context, activityId)
    // WorkManager retries it until it gets through, so it does not depend on the SDK runtime being up.
    runCatching { LiveUpdateReports.schedule(context, activityId, "ended") }
    return true
  }

  fun optOut() {
    val current = requireRuntime()
    val (subscriptionId, credential) = requireSubscription(current)
    current.api.optOut(subscriptionId, credential, channel = "push")
  }

  fun optIn() {
    val current = requireRuntime()
    val (subscriptionId, credential) = requireSubscription(current)
    current.api.optIn(subscriptionId, credential, channel = "push")
  }

  /**
   * Opt this Contact out of In-app messages (the `in_app` channel, independent of push).
   * Cached messages stop showing immediately. Like [optOut], call it off the main thread.
   */
  fun optOutInApp() {
    val current = requireRuntime()
    val (subscriptionId, credential) = requireSubscription(current)
    current.api.optOut(subscriptionId, credential, channel = "in_app")
    current.inApp.clearLocalState()
  }

  /** Opt this Contact back in to In-app messages. Like [optOut], call it off the main thread. */
  fun optInInApp() {
    val current = requireRuntime()
    val (subscriptionId, credential) = requireSubscription(current)
    current.api.optIn(subscriptionId, credential, channel = "in_app")
  }

  /**
   * Draw In-app messages yourself. While a presenter is set the SDK draws nothing: you receive
   * the message and a handle, and report `impression()`, `clicked(buttonId)` and `dismissed()`.
   * Pass null to go back to the SDK's layouts.
   */
  fun setInAppMessagePresenter(presenter: InAppMessagePresenter?) {
    inAppPresenter = presenter
    runtime?.inApp?.presenter = presenter
  }

  /** Observe In-app messages being displayed, clicked and dismissed. */
  fun addInAppMessageListener(listener: InAppMessageListener) {
    inAppListeners.addIfAbsent(listener)
    runtime?.inApp?.addListener(listener)
  }

  fun removeInAppMessageListener(listener: InAppMessageListener) {
    inAppListeners.remove(listener)
    runtime?.inApp?.removeListener(listener)
  }

  /**
   * Set a local trigger. Triggers stay on the device and are passed to your presenter; they do
   * not decide which message shows.
   */
  fun addTrigger(key: String, value: String) {
    inAppTriggers[key] = value
    runtime?.inApp?.addTrigger(key, value)
  }

  fun addTriggers(triggers: Map<String, String>) {
    inAppTriggers.putAll(triggers)
    runtime?.inApp?.addTriggers(triggers)
  }

  fun removeTrigger(key: String) {
    inAppTriggers.remove(key)
    runtime?.inApp?.removeTrigger(key)
  }

  fun clearTriggers() {
    inAppTriggers.clear()
    runtime?.inApp?.clearTriggers()
  }

  fun getTriggers(): Map<String, String> = inAppTriggers.toMap()

  /** Pause or resume showing In-app messages on this device. Messages wait while paused. */
  fun setInAppMessagesPaused(paused: Boolean) {
    inAppPaused = paused
    runtime?.inApp?.paused = paused
  }

  fun isInAppMessagesPaused(): Boolean = inAppPaused

  /**
   * Override automatically collected Properties for subsequent register / token /
   * session calls. Null fields keep the auto-collected value.
   */
  fun setDeviceProperties(properties: DeviceProperties) {
    requireRuntime()
    synchronized(lock) {
      runtime = runtime?.copy(deviceProperties = properties)
    }
  }

  /**
   * Upsert Contact Attributes for the logged-in Contact
   * (`PUT /mobile/subscriptions/{id}/attributes`).
   * A `null` value removes that Attribute.
   */
  fun setAttributes(attributes: Map<String, Any?>) {
    val current = requireRuntime()
    current.externalUserId ?: throw ComRaidException.NotReady()
    val (subscriptionId, credential) = requireSubscription(current)
    current.api.upsertAttributes(subscriptionId, credential, attributes)
  }

  /**
   * Enqueue a delivered ACK and flush it on the SDK's background thread, so any thread may call it.
   * Returns false when ids are blank.
   */
  fun acknowledgeDelivered(deliveryId: String, attributionToken: String): Boolean {
    val current = requireRuntime()
    if (deliveryId.isBlank() || attributionToken.isBlank()) return false
    current.ackQueue.enqueueFromPayload(
      AckKind.DELIVERED,
      mapOf(
        "cr_delivery_id" to deliveryId.trim(),
        "cr_attribution_token" to attributionToken.trim(),
      ),
    )
    current.ackQueue.flushAsync()
    return true
  }

  /** Enqueue an opened ACK (optional action button id) and flush it on the SDK's background thread. */
  fun acknowledgeOpened(
    deliveryId: String,
    attributionToken: String,
    actionId: String? = null,
  ): Boolean {
    val current = requireRuntime()
    if (deliveryId.isBlank() || attributionToken.isBlank()) return false
    current.ackQueue.enqueueFromPayload(
      AckKind.OPENED,
      mapOf(
        "cr_delivery_id" to deliveryId.trim(),
        "cr_attribution_token" to attributionToken.trim(),
      ),
      actionId = actionId,
    )
    current.ackQueue.flushAsync()
    return true
  }

  /** Flush any durable ACK backlog (safe to call from Application.onCreate). */
  fun flushAcks() {
    runtime?.ackQueue?.flushAsync()
  }

  /** Test seam: flush the ACK queue on the calling thread so a test can assert on the requests. */
  internal fun flushAcksForTests() {
    runtime?.ackQueue?.flush()
  }

  fun schedule(request: ComRaidScheduleRequest): ComRaidScheduleResult {
    val current = requireRuntime()
    val scheduler = current.scheduler ?: throw ComRaidException.NotConfigured()
    val store = current.scheduleStore ?: throw ComRaidException.NotConfigured()
    require(request.notification.id.isNotBlank()) { "Notification id must not be blank" }
    validatePinned(request.notification)
    if (request.triggerAtMillis <= clock()) {
      throw ComRaidException.InvalidSchedule("triggerAtMillis must be in the future")
    }
    val result = scheduler.schedule(request, current.configuration)
    store.put(request.copy(precision = result.appliedPrecision))
    return result
  }

  /**
   * Starts a timer that posts a Local notification when it ends. With [showCountdown] a live
   * countdown notification shows while it runs (at most 24 hours).
   */
  fun startTimer(
    notification: ComRaidNotification,
    durationMillis: Long,
    precision: SchedulePrecision = SchedulePrecision.INEXACT,
    fallbackPolicy: FallbackPolicy = FallbackPolicy.FAIL,
    showCountdown: Boolean = false,
  ): ComRaidScheduleResult {
    if (durationMillis <= 0) throw ComRaidException.InvalidSchedule("durationMillis must be positive")
    if (showCountdown && durationMillis > MAX_COUNTDOWN_MILLIS) {
      throw ComRaidException.InvalidSchedule("A countdown can be at most 24 hours")
    }
    val current = requireRuntime()
    val timerStore = current.timerStore ?: throw ComRaidException.NotConfigured()
    val triggerAtMillis = clock() + durationMillis
    val result = schedule(
      ComRaidScheduleRequest(
        notification = notification,
        triggerAtMillis = triggerAtMillis,
        precision = precision,
        fallbackPolicy = fallbackPolicy,
      ),
    )
    timerStore.put(
      ComRaidTimer(
        id = notification.id,
        notification = notification,
        state = TimerState.RUNNING,
        targetAtMillis = result.triggerAtMillis,
        remainingDurationMillis = durationMillis,
        precision = precision,
        fallbackPolicy = fallbackPolicy,
        showCountdown = showCountdown,
      ),
    )
    if (showCountdown) {
      showCountdown(current, notification, result.triggerAtMillis)
    } else {
      removeCountdown(notification.id)
    }
    return result
  }

  fun pauseTimer(id: String): ComRaidTimer {
    val current = requireRuntime()
    val scheduler = current.scheduler ?: throw ComRaidException.NotConfigured()
    val scheduleStore = current.scheduleStore ?: throw ComRaidException.NotConfigured()
    val timerStore = current.timerStore ?: throw ComRaidException.NotConfigured()
    val existing = timerStore.all().firstOrNull { it.id == id }
      ?: throw ComRaidException.TimerNotFound()
    if (existing.state != TimerState.RUNNING || existing.targetAtMillis == null) {
      throw ComRaidException.TimerNotPaused()
    }
    val remaining = maxOf(0L, existing.targetAtMillis - clock())
    val paused = existing.copy(
      state = TimerState.PAUSED,
      targetAtMillis = null,
      remainingDurationMillis = remaining,
    )
    scheduler.cancel(id)
    scheduleStore.remove(id)
    timerStore.put(paused)
    removeCountdown(id)
    return paused
  }

  fun resumeTimer(id: String): ComRaidTimer {
    val current = requireRuntime()
    val timerStore = current.timerStore ?: throw ComRaidException.NotConfigured()
    val existing = timerStore.all().firstOrNull { it.id == id }
      ?: throw ComRaidException.TimerNotFound()
    if (existing.state != TimerState.PAUSED) throw ComRaidException.TimerNotPaused()
    val remaining = maxOf(existing.remainingDurationMillis, 100L)
    val triggerAtMillis = clock() + remaining
    val result = schedule(
      ComRaidScheduleRequest(
        notification = existing.notification,
        triggerAtMillis = triggerAtMillis,
        precision = existing.precision,
        fallbackPolicy = existing.fallbackPolicy,
      ),
    )
    val resumed = existing.copy(
      state = TimerState.RUNNING,
      targetAtMillis = result.triggerAtMillis,
      remainingDurationMillis = remaining,
    )
    timerStore.put(resumed)
    if (resumed.showCountdown) showCountdown(current, resumed.notification, result.triggerAtMillis)
    return resumed
  }

  fun cancelTimer(id: String) {
    val current = requireRuntime()
    val scheduler = current.scheduler ?: throw ComRaidException.NotConfigured()
    val scheduleStore = current.scheduleStore ?: throw ComRaidException.NotConfigured()
    val timerStore = current.timerStore ?: throw ComRaidException.NotConfigured()
    scheduler.cancel(id)
    scheduleStore.remove(id)
    removeCountdown(id)
    val existing = timerStore.all().firstOrNull { it.id == id } ?: return
    timerStore.put(
      existing.copy(
        state = TimerState.CANCELLED,
        targetAtMillis = null,
      ),
    )
  }

  fun timers(): List<ComRaidTimer> {
    val current = requireRuntime()
    val timerStore = current.timerStore ?: throw ComRaidException.NotConfigured()
    return timerStore.all()
  }

  /** Cancels a pending Local notification or timer and removes it if it is already showing. */
  fun cancel(id: String) {
    val current = requireRuntime()
    val scheduler = current.scheduler ?: throw ComRaidException.NotConfigured()
    val store = current.scheduleStore ?: throw ComRaidException.NotConfigured()
    scheduler.cancel(id)
    store.remove(id)
    applicationContext?.let { LocalNotifications.remove(it, id) }
    current.timerStore?.all()?.firstOrNull { it.id == id }?.let { existing ->
      current.timerStore.put(
        existing.copy(
          state = TimerState.CANCELLED,
          targetAtMillis = null,
        ),
      )
    }
  }

  fun pendingSchedules(): List<ComRaidScheduleRequest> {
    val current = requireRuntime()
    val store = current.scheduleStore ?: throw ComRaidException.NotConfigured()
    return store.all()
  }

  internal fun restore(context: Context) {
    restoreInternal()
  }

  private fun restoreInternal() {
    val current = runtime ?: return
    // One outcome per restore run: failure when any step failed (steps already swallowed stay swallowed).
    val reporter = diagnostics()
    var firstError: Throwable? = null
    val onError: (Throwable) -> Unit = { if (firstError == null) firstError = it }
    try {
      restoreSteps(current, onError)
    } catch (e: Exception) {
      reporter.throwable(Operations.LOCAL_RESTORE, e)
      throw e
    }
    val error = firstError
    if (error != null) reporter.throwable(Operations.LOCAL_RESTORE, error) else reporter.success(Operations.LOCAL_RESTORE)
  }

  private fun restoreSteps(current: Runtime, onError: (Throwable) -> Unit) {
    applicationContext?.let { LocalNotifications.restore(it, current.configuration, clock()) }
    val store = current.scheduleStore ?: return
    val scheduler = current.scheduler ?: return
    val now = clock()
    store.all().forEach { request ->
      if (request.triggerAtMillis > now) {
        runCatching { scheduler.schedule(request, current.configuration) }.onFailure(onError)
      } else {
        // Came due while the device was off (alarms do not survive a reboot): show it now. A
        // normally fired alarm already removed its row, so this cannot double-fire.
        showOverdue(current, request.notification, now, onError)
        store.remove(request.notification.id)
        current.timerStore?.markCompleted(request.notification.id)
      }
    }
    // Re-arm running timers if the schedule row was lost but the timer survived reboot.
    current.timerStore?.all()?.forEach { timer ->
      if (timer.state != TimerState.RUNNING) return@forEach
      val target = timer.targetAtMillis ?: return@forEach
      if (target <= now) {
        showOverdue(current, timer.notification, now, onError)
        current.timerStore.markCompleted(timer.id)
        store.remove(timer.id)
        return@forEach
      }
      if (store.all().none { it.notification.id == timer.id }) {
        val request = ComRaidScheduleRequest(
          notification = timer.notification,
          triggerAtMillis = target,
          precision = timer.precision,
          fallbackPolicy = timer.fallbackPolicy,
        )
        runCatching {
          val result = scheduler.schedule(request, current.configuration)
          store.put(request.copy(precision = result.appliedPrecision))
        }.onFailure(onError)
      }
    }
  }

  private fun showOverdue(
    current: Runtime,
    notification: ComRaidNotification,
    now: Long,
    onError: (Throwable) -> Unit,
  ) {
    val channelId = notification.channelId ?: current.configuration.defaultChannelId
    val icon = current.configuration.smallIconResourceId
    val override = dueNotifierForTests
    if (override != null) {
      override(notification, channelId, icon, now)
      return
    }
    val context = applicationContext ?: return
    if (icon == 0) return
    runCatching { LocalNotifications.showDue(context, notification, channelId, icon, now) }.onFailure(onError)
  }

  internal fun markDelivered(id: String) {
    runtime?.scheduleStore?.remove(id)
    runtime?.timerStore?.markCompleted(id)
  }

  private fun showCountdown(current: Runtime, notification: ComRaidNotification, endsAtMillis: Long) {
    val context = applicationContext ?: return
    LocalNotifications.showCountdown(context, current.configuration, notification, endsAtMillis, clock())
  }

  private fun removeCountdown(id: String) {
    applicationContext?.let { LocalNotifications.removeCountdown(it, id) }
  }

  private fun validatePinned(notification: ComRaidNotification) {
    if (!notification.pinned) return
    if (notification.pinnedDurationMillis !in 1..ComRaidNotification.MAX_PINNED_DURATION_MILLIS) {
      throw ComRaidException.InvalidSchedule("pinnedDurationMillis must be positive and at most 24 hours")
    }
  }

  private fun validateConfiguration(configuration: ComRaidConfiguration) {
    require(configuration.appId.isNotBlank()) { "appId is required (cr_app_…)" }
  }

  private fun registerAfterPermissionGrant(onResult: (granted: Boolean) -> Unit) {
    register { result ->
      onResult(result.isSuccess)
    }
  }

  private fun registerBlockingInternal() {
    val current = requireRuntime()
    // One outcome per register call (every retry is a new call by the host); never the exception message.
    val reporter = diagnostics()
    try {
      val token = current.tokenProvider.currentToken()
      val result = current.api.register(
        token = token,
        properties = resolvedProperties(current),
        subscriptionCredential = current.subscriptionStore.credential,
      )
      current.subscriptionStore.save(result.subscriptionId, result.credential)
      current.sessionTracker.markSessionRecorded()
    } catch (e: Exception) {
      reporter.throwable(Operations.REGISTER, e)
      throw e
    }
    reporter.success(Operations.REGISTER)
  }

  private fun diagnostics(): DiagnosticsReporter = Diag.forContext(applicationContext)

  private fun requireRuntime(): Runtime =
    runtime ?: throw ComRaidException.NotConfigured()

  private fun requireSubscription(current: Runtime): Pair<String, String> {
    val subscriptionId = current.subscriptionStore.subscriptionId
    val credential = current.subscriptionStore.credential
    if (subscriptionId.isNullOrBlank() || credential.isNullOrBlank()) {
      throw ComRaidException.NotReady()
    }
    return subscriptionId to credential
  }

  private fun resolvedProperties(current: Runtime): DeviceProperties =
    mergeDeviceProperties(current.deviceInfoProvider.collect(), current.deviceProperties)

  private fun registerProcessLifecycle(appContext: Context) {
    if (!lifecycleRegistered.compareAndSet(false, true)) return
    val application = appContext as? android.app.Application ?: return
    application.registerActivityLifecycleCallbacks(
      object : android.app.Application.ActivityLifecycleCallbacks {
        private val tracker = ForegroundCounter(
          onForeground = { onAppForeground(async = true) },
          onBackground = { onAppBackground() },
        )

        override fun onActivityStarted(activity: android.app.Activity) = tracker.started()

        override fun onActivityStopped(activity: android.app.Activity) = tracker.stopped()

        override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) = Unit
        override fun onActivityResumed(activity: android.app.Activity) {
          // An Activity already started before configure() was never counted: resumed means foreground.
          tracker.resumed()
          this@ComRaid.onActivityResumed(activity)
        }

        override fun onActivityPaused(activity: android.app.Activity) {
          this@ComRaid.onActivityPaused(activity)
        }
        override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) = Unit
        override fun onActivityDestroyed(activity: android.app.Activity) = Unit
      },
    )
  }

  /**
   * Counts started Activities, clamped at 0. When the SDK was configured after the first Activity
   * started, that Activity was never counted; [resumed] recovers it so the foreground event is not lost.
   */
  internal class ForegroundCounter(
    private val onForeground: () -> Unit,
    private val onBackground: () -> Unit,
  ) {
    private var count = 0

    @Synchronized
    fun started() {
      if (count++ == 0) onForeground()
    }

    @Synchronized
    fun stopped() {
      if (count == 0) return
      if (--count == 0) onBackground()
    }

    @Synchronized
    fun resumed() {
      if (count == 0) {
        count = 1
        onForeground()
      }
    }
  }

  /** A previous FCM token refresh failed: try again now that the app is in front. */
  private fun retryDirtyTokenRefresh() {
    val context = applicationContext ?: return
    val state = TokenRefreshState(context)
    if (!state.isDirty) return
    SdkExecutors.worker.execute {
      TokenRefreshRetry.attempt(
        state = state,
        refresh = { onPushTokenRefresh() },
        scheduleRetry = { TokenRefreshScheduler.schedule(context) },
        reporter = Diag.forContext(context),
      )
    }
  }

  private fun onAppBackground() {
    runtime?.sessionTracker?.onBackground()
  }

  private fun onActivityResumed(activity: android.app.Activity) {
    inAppActivityTracker.resumed(activity)
    runtime?.inApp?.onHostReady()
  }

  private fun onActivityPaused(activity: android.app.Activity) {
    inAppActivityTracker.paused(activity)
  }

  private fun onAppForeground(async: Boolean) {
    val current = runtime ?: return
    retryDirtyTokenRefresh()
    // In-app messages are fetched on every foreground, independent of the session debounce below.
    current.inApp.onForeground()
    if (!current.sessionTracker.shouldRecordSession()) return
    val subscriptionId = current.subscriptionStore.subscriptionId
    val credential = current.subscriptionStore.credential
    if (subscriptionId.isNullOrBlank() || credential.isNullOrBlank()) return
    val work = {
      val reporter = diagnostics()
      runCatching {
        val latest = runtime ?: return@runCatching
        val id = latest.subscriptionStore.subscriptionId ?: return@runCatching
        val cred = latest.subscriptionStore.credential ?: return@runCatching
        latest.api.session(id, cred, resolvedProperties(latest))
        latest.sessionTracker.markSessionRecorded()
        reporter.success(Operations.SESSION)
      }.onFailure { reporter.throwable(Operations.SESSION, it) }
    }
    if (async) {
      thread(name = "comraid-session", isDaemon = true) { work() }
    } else {
      work()
    }
  }

  private data class Runtime(
    val configuration: ComRaidConfiguration,
    val scheduleStore: ScheduleStore?,
    val timerStore: TimerStore?,
    val scheduler: NotificationScheduler?,
    val subscriptionStore: SubscriptionStore,
    val api: MobileApiClient,
    val tokenProvider: TokenProvider,
    val ackQueue: AckQueue,
    val deviceProperties: DeviceProperties?,
    val externalUserId: String?,
    val deviceInfoProvider: DeviceInfoProvider,
    val sessionTracker: SessionTracker,
    val inApp: InAppMessageManager,
  )

  /** Build the manager and replay registrations made before (or independent of) configure. */
  private fun buildInAppManager(
    api: MobileApiClient,
    store: SubscriptionStore,
    ackQueue: AckQueue,
    blobStore: JsonBlobStore,
    clock: () -> Long,
    runInBackground: (() -> Unit) -> Unit,
    runOnMain: (() -> Unit) -> Unit,
    flush: () -> Unit,
    reporter: DiagnosticsReporter,
  ): InAppMessageManager {
    val manager = InAppMessageManager(
      fetcher = {
        val id = store.subscriptionId
        val credential = store.credential
        if (id.isNullOrBlank() || credential.isNullOrBlank()) {
          throw com.comraid.android.internal.NoRegisteredSubscription()
        }
        api.listInAppMessages(id, credential)
      },
      acks = AckQueueInAppSink(ackQueue, clock, flush),
      store = blobStore,
      clock = clock,
      runInBackground = runInBackground,
      runOnMain = runOnMain,
      display = DefaultInAppDisplay({ inAppActivityTracker.current() }),
      reporter = reporter,
    )
    manager.presenter = inAppPresenter
    manager.paused = inAppPaused
    manager.addTriggers(inAppTriggers)
    inAppListeners.forEach { manager.addListener(it) }
    return manager
  }

  private class InMemoryAckQueueStoreForTests : AckQueueStore {
    private val map = mutableMapOf<String, String>()
    override fun get(key: String): String? = map[key]
    override fun set(key: String, value: String) {
      map[key] = value
    }
  }
}
