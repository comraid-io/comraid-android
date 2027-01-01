@file:Suppress("unused") // public API: called by host apps

package com.comraid.android

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.VisibleForTesting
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
import com.comraid.android.internal.EncryptedSubscriptionStore
import com.comraid.android.internal.FcmTokenProvider
import com.comraid.android.internal.HttpTransport
import com.comraid.android.internal.InAppRegistrations
import com.comraid.android.internal.InMemoryJsonBlobStore
import com.comraid.android.internal.LiveUpdateDismissal
import com.comraid.android.internal.LiveUpdateNotifier
import com.comraid.android.internal.LiveUpdateReports
import com.comraid.android.internal.LocalNotifications
import com.comraid.android.internal.LocalSchedules
import com.comraid.android.internal.MessageListenerRegistry
import com.comraid.android.internal.MobileApiClient
import com.comraid.android.internal.NotificationChannels
import com.comraid.android.internal.NotificationPermission
import com.comraid.android.internal.NotificationPermissionState
import com.comraid.android.internal.NotificationScheduler
import com.comraid.android.internal.PermissionSyncStore
import com.comraid.android.internal.PrefsJsonBlobStore
import com.comraid.android.internal.ProcessLifecycle
import com.comraid.android.internal.RemoteMessageMapper
import com.comraid.android.internal.RemoteNotificationDisplay
import com.comraid.android.internal.ScheduleStore
import com.comraid.android.internal.SdkConfigStore
import com.comraid.android.internal.SdkExecutors
import com.comraid.android.internal.SdkRuntime
import com.comraid.android.internal.SessionTracker
import com.comraid.android.internal.SharedPreferencesAckQueueStore
import com.comraid.android.internal.SubscriptionStore
import com.comraid.android.internal.TimerStore
import com.comraid.android.internal.TokenProvider
import com.comraid.android.internal.TokenRefreshRetry
import com.comraid.android.internal.TokenRefreshScheduler
import com.comraid.android.internal.TokenRefreshState
import com.comraid.android.internal.UrlConnectionHttpTransport
import com.comraid.android.internal.WorkManagerAckFlushScheduler
import com.comraid.android.internal.diagnostics.CrashSafety
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.DiagnosticsReporter
import com.comraid.android.internal.diagnostics.Operations
import com.comraid.android.internal.inAppStateKey
import com.comraid.android.internal.mergeDeviceProperties
import com.comraid.android.listeners.InAppMessageListener
import com.comraid.android.listeners.InAppMessagePresenter
import com.comraid.android.listeners.RemoteMessageListener
import com.comraid.android.listeners.TokenRefreshListener
import com.comraid.android.models.ComRaidCapabilities
import com.comraid.android.models.ComRaidException
import com.comraid.android.models.ComRaidLiveActivity
import com.comraid.android.models.ComRaidNotification
import com.comraid.android.models.ComRaidScheduleRequest
import com.comraid.android.models.ComRaidScheduleResult
import com.comraid.android.models.ComRaidTimer
import com.comraid.android.models.CountdownStyle
import com.comraid.android.models.DeviceProperties
import com.comraid.android.models.FallbackPolicy
import com.comraid.android.models.SchedulePrecision
import java.lang.ref.WeakReference
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

public object ComRaid {
  private const val PERMISSION_REQUEST_CODE = 24_601
  private val lock = Any()

  // Held while a Subscription the server no longer accepts is replaced, so calls that fail together replace it once.
  private val recoveryLock = Any()

  @Volatile private var runtime: SdkRuntime? = null

  // Every caller that asked while a prompt was on screen; all get the one answer. Guarded by [lock].
  private val permissionCallbacks = mutableListOf<(Boolean) -> Unit>()

  // The Activity on screen right now, and the callers waiting for one. Guarded by [lock].
  private var resumedActivity: WeakReference<Activity>? = null
  private val activityWaiters = mutableListOf<(Activity) -> Unit>()

  @Volatile private var applicationContext: Context? = null

  @Volatile private var backgroundHandlerRegistered = false

  @Volatile private var clock: () -> Long = { System.currentTimeMillis() }

  @Volatile private var dueNotifierForTests: ((ComRaidNotification, String, Int, Long) -> Unit)? = null
  private val listeners = MessageListenerRegistry()
  private val inApp = InAppRegistrations { runtime?.inApp }
  private val lifecycle = ProcessLifecycle(
    onForeground = { onAppForeground(async = true) },
    onBackground = { onAppBackground() },
    onResumed = { activityResumed(it) },
    onPaused = { activityPaused(it) }
  )

  public fun configure(context: Context, configuration: ComRaidConfiguration) {
    validateConfiguration(configuration)
    val appContext = context.applicationContext
    applicationContext = appContext
    CrashSafety.start(appContext)
    SdkConfigStore(appContext).save(configuration)
    NotificationChannels.ensureDefault(appContext, configuration)
    val store = EncryptedSubscriptionStore.forContext(appContext)
    val transport = UrlConnectionHttpTransport(configuration.apiBaseUrl)
    val api = MobileApiClient(configuration.appId.trim(), transport)
    NotificationChannels.syncCategoriesAsync(appContext, api)
    val tokenProvider = FcmTokenProvider()
    val ackQueue = AckQueue(
      apiBaseUrl = configuration.apiBaseUrl,
      store = SharedPreferencesAckQueueStore(appContext),
      transport = transport,
      flushScheduler = WorkManagerAckFlushScheduler(appContext),
      reporter = Diag.forContext(appContext)
    )
    synchronized(lock) {
      clock = { System.currentTimeMillis() }
      runtime = SdkRuntime(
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
        inApp = this.inApp.buildManager(
          api = api,
          store = store,
          ackQueue = ackQueue,
          blobStore = PrefsJsonBlobStore(
            appContext,
            "comraid_in_app",
            inAppStateKey(configuration.apiBaseUrl, configuration.appId)
          ),
          clock = { System.currentTimeMillis() },
          runInBackground = { SdkExecutors.worker.execute(it) },
          runOnMain = { SdkExecutors.postMain(it) },
          flush = { ackQueue.flushAsync() },
          reporter = Diag.forContext(appContext)
        )
      )
    }
    catchUpWithForeground(appContext)
    ackQueue.flushAsync()
  }

  /** Starts watching Activities at process start, so a later [configure] knows what is on screen. */
  internal fun watchActivities(appContext: Context) {
    lifecycle.register(appContext)
  }

  /**
   * A host may configure after its first screen is already open (React Native does, from JavaScript).
   * No further lifecycle event arrives then, so run the foreground work now.
   */
  private fun catchUpWithForeground(appContext: Context) {
    val alreadyInFront = lifecycle.isForeground
    lifecycle.register(appContext)
    if (alreadyInFront) SdkExecutors.postMain { onAppForeground(async = true) }
  }

  /** Test seam: the step [configure] ends with, for [configureForTests]. */
  @VisibleForTesting
  internal fun catchUpWithForegroundForTests(context: Context) {
    catchUpWithForeground(context.applicationContext)
  }

  /**
   * Test seam: configure with injectable HTTP transport, token provider, subscription store,
   * and ACK queue store. Optional schedule/timer stores and scheduler enable Local notification tests.
   */
  @VisibleForTesting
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
    context: Context? = null
  ) {
    validateConfiguration(configuration)
    applicationContext = context?.applicationContext
    val api = MobileApiClient(configuration.appId.trim(), transport)
    val ackQueue = AckQueue(
      apiBaseUrl = configuration.apiBaseUrl,
      store = ackQueueStore,
      transport = transport,
      reporter = Diag.forContext(applicationContext)
    )
    synchronized(lock) {
      this.clock = clock
      runtime = SdkRuntime(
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
        inApp = this.inApp.buildManager(
          api = api,
          store = subscriptionStore,
          ackQueue = ackQueue,
          blobStore = InMemoryJsonBlobStore(),
          clock = clock,
          runInBackground = { it() },
          runOnMain = { it() },
          flush = {},
          reporter = Diag.forContext(applicationContext)
        )
      )
    }
  }

  @VisibleForTesting
  internal fun resetForTests() {
    synchronized(lock) {
      applicationContext?.let { PermissionSyncStore(it).clear() }
      runtime = null
      permissionCallbacks.clear()
      resumedActivity = null
      activityWaiters.clear()
      applicationContext = null
      backgroundHandlerRegistered = false
      clock = { System.currentTimeMillis() }
      lifecycle.reset()
      dueNotifierForTests = null
      listeners.clear()
      inApp.clear()
    }
  }

  /** Test seam: observe overdue notifications shown by restore instead of posting them. */
  @VisibleForTesting
  internal fun setDueNotifierForTests(notifier: ((ComRaidNotification, String, Int, Long) -> Unit)?) {
    dueNotifierForTests = notifier
  }

  /** Test seam: boot / time-change restore without a Context. */
  @VisibleForTesting
  internal fun restoreForTests() {
    restore()
  }

  /** Test seam: simulate process foreground without ProcessLifecycleOwner. */
  @VisibleForTesting
  internal fun handleAppForegroundForTests() {
    onAppForeground(async = false)
  }

  /** Test seam: simulate process background without ProcessLifecycleOwner. */
  @VisibleForTesting
  internal fun handleAppBackgroundForTests() {
    onAppBackground()
  }

  /** Test seam: an Activity came on screen (the SDK tracks this itself in production). */
  @VisibleForTesting
  internal fun handleActivityResumedForTests(activity: Activity) {
    activityResumed(activity)
  }

  /** Test seam: an Activity left the screen. */
  @VisibleForTesting
  internal fun handleActivityPausedForTests(activity: Activity) {
    activityPaused(activity)
  }

  /**
   * The push token from Firebase (FCM), not a ComRaid Subscription id. Waits for Firebase for up to
   * 30 seconds: never call it on the main thread.
   */
  public fun getToken(): String {
    if (SdkExecutors.isMainThread()) {
      throw IllegalStateException(
        "ComRaid.getToken must not be called on the main thread; call it from a background thread"
      )
    }
    return requireRuntime().tokenProvider.currentToken()
  }

  /**
   * Runs only while the app is open. Once you add it, you decide what to show: call
   * [presentNotification], show your own UI, or do nothing. To keep pushes showing by themselves as
   * well, set `displayForegroundNotifications` to `true`. Adding the same listener twice does nothing.
   */
  public fun addForegroundMessageListener(listener: RemoteMessageListener) {
    addForegroundMessageListener(listener, isHandler = true)
  }

  /**
   * For SDK wrappers such as React Native, which stay attached to forward events. With [isHandler]
   * `false` the listener gets the same events but does not stop pushes from showing by themselves.
   * Call it again with the same listener to change [isHandler].
   */
  public fun addForegroundMessageListener(listener: RemoteMessageListener, isHandler: Boolean) {
    listeners.addForeground(listener, isHandler)
  }

  /** Removes a listener added with [addForegroundMessageListener]. */
  public fun removeForegroundMessageListener(listener: RemoteMessageListener) {
    listeners.removeForeground(listener)
  }

  /** Listens for pushes that arrive while the app is not in front. Adding the same listener twice does nothing. */
  public fun addBackgroundMessageListener(listener: RemoteMessageListener) {
    listeners.background.addIfAbsent(listener)
  }

  /** Removes a listener added with [addBackgroundMessageListener]. */
  public fun removeBackgroundMessageListener(listener: RemoteMessageListener) {
    listeners.background.remove(listener)
  }

  /**
   * Listens for taps on notifications and their action buttons. The SDK never opens links itself:
   * route the event's `deepLink` here.
   */
  public fun addNotificationOpenedListener(listener: RemoteMessageListener) {
    listeners.opened.addIfAbsent(listener)
  }

  /** Removes a listener added with [addNotificationOpenedListener]. */
  public fun removeNotificationOpenedListener(listener: RemoteMessageListener) {
    listeners.opened.remove(listener)
  }

  /** Listens for a new push token. */
  public fun addTokenRefreshListener(listener: TokenRefreshListener) {
    listeners.tokenRefresh.addIfAbsent(listener)
  }

  /** Removes a listener added with [addTokenRefreshListener]. */
  public fun removeTokenRefreshListener(listener: TokenRefreshListener) {
    listeners.tokenRefresh.remove(listener)
  }

  /**
   * Cold-start tap payload, if any. Cleared after the first successful read.
   */
  public fun getInitialNotification(): RemoteMessageEvent? = listeners.takeInitialNotification()

  /**
   * Consume a host Activity launch [Intent] (system-tray tap with `cr_*` extras).
   * Records opened when attribution is present and surfaces
   * [getInitialNotification] / opened listeners.
   */
  public fun consumeLaunchIntent(intent: Intent?, coldStart: Boolean = false): RemoteMessageEvent? {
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
    ackContext: Context? = null
  ): RemoteMessageEvent {
    val trimmedAction = actionId?.takeIf { it.isNotBlank() }
    val event = RemoteMessageMapper.toEvent(data, trimmedAction)
    val queue = runtime?.ackQueue
      ?: (ackContext ?: applicationContext)?.let { BackgroundAckHelpers.from(it)?.queue }
    if (queue != null) {
      queue.enqueueFromPayload(AckKind.OPENED, data, trimmedAction)
      queue.flushAsync()
    }
    listeners.deliverOpened(event, coldStart)
    return event
  }

  /**
   * Post a local tray item from a received message's title/body/actions (optional promotion).
   * Body/action taps auto ACK opened (with actionId for actions).
   */
  public fun presentNotification(event: RemoteMessageEvent) {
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
   * Removes a shown push from the notification shade. [id] is the `deliveryId` of the received event.
   * Does nothing when it is not showing. Test sends have no delivery id. For Local notifications
   * use [cancel].
   */
  public fun removeNotification(id: String) {
    val ctx = applicationContext ?: throw ComRaidException.NotConfigured()
    if (id.isBlank()) return
    RemoteNotificationDisplay.remove(ctx, id.trim())
  }

  /**
   * Marks that a JS background message handler is registered (RN Headless path).
   * Receive still never auto-opens; this only gates background event delivery to JS.
   */
  public fun setBackgroundHandlerRegistered(registered: Boolean) {
    backgroundHandlerRegistered = registered
  }

  /** Whether [setBackgroundHandlerRegistered] was last called with `true`. */
  public fun isBackgroundHandlerRegistered(): Boolean = backgroundHandlerRegistered

  /** Present from raw FCM-shaped data map (title via `cr_title`). */
  public fun presentNotification(data: Map<String, String>) {
    presentNotification(RemoteMessageMapper.toEvent(data))
  }

  internal fun hasForegroundHandler(): Boolean = listeners.hasForegroundHandler

  internal fun notifyMessageReceived(data: Map<String, String>, appInForeground: Boolean) {
    listeners.deliverReceived(RemoteMessageMapper.toEvent(data), appInForeground)
  }

  internal fun notifyTokenRefresh(token: String) {
    listeners.deliverToken(token)
  }

  /**
   * What this device currently allows: showing notifications, and exact alarms. Read it again when
   * your app returns to the screen, because the user can change it in Settings.
   */
  public fun capabilities(context: Context): ComRaidCapabilities {
    val alarmManager = context.getSystemService(AlarmManager::class.java)
    val exactAvailable = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
    val permissionGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    return ComRaidCapabilities(
      notificationsEnabled = permissionGranted && NotificationManagerCompat.from(context)
        .areNotificationsEnabled(),
      exactAlarmsAvailable = exactAvailable
    )
  }

  /**
   * Requests notification permission when needed, then registers a Subscription if granted.
   * Configure only stores settings; this is when token fetch + register run (on the SDK
   * executor). [onResult] is invoked on the main thread after register completes when
   * permission is granted (`true` on success, `false` if register fails) so hosts never hang.
   * Channels are created in [configure] before this runs (Android 13+ prerequisite).
   *
   * Calling again while the system prompt is on screen does not start a second prompt: every
   * caller gets the same answer.
   */
  public fun requestPermission(activity: Activity, onResult: (granted: Boolean) -> Unit) {
    requireRuntime()
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
      ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) ==
      PackageManager.PERMISSION_GRANTED
    ) {
      if (NotificationManagerCompat.from(activity).areNotificationsEnabled()) {
        registerAfterPermissionGrant(onResult)
      } else {
        reportPermissionIfSubscribed()
        onResult(false)
      }
      return
    }
    val startPrompt = synchronized(lock) {
      permissionCallbacks += onResult
      permissionCallbacks.size == 1
    }
    if (!startPrompt) return
    markPermissionRequested()
    ActivityCompat.requestPermissions(
      activity,
      arrayOf(Manifest.permission.POST_NOTIFICATIONS),
      PERMISSION_REQUEST_CODE
    )
  }

  /**
   * Same as [requestPermission] with an Activity, for a host that calls it before any screen is
   * showing (for example at app start). When no Activity is on screen yet, this waits and asks as
   * soon as one appears, so the prompt is not lost. Nothing is delivered until then. Your Activity
   * must still forward [onRequestPermissionsResult].
   */
  public fun requestPermission(onResult: (granted: Boolean) -> Unit) {
    requireRuntime()
    val activity = synchronized(lock) {
      val current = resumedActivity?.get()
      if (current == null) activityWaiters += { requestPermission(it, onResult) }
      current
    }
    if (activity != null) requestPermission(activity, onResult)
  }

  private fun activityResumed(activity: Activity) {
    inApp.activityResumed(activity)
    val waiters = synchronized(lock) {
      resumedActivity = WeakReference(activity)
      activityWaiters.toList().also { activityWaiters.clear() }
    }
    waiters.forEach { it(activity) }
  }

  private fun activityPaused(activity: Activity) {
    inApp.activityPaused(activity)
    synchronized(lock) {
      if (resumedActivity?.get() === activity) resumedActivity = null
    }
  }

  /**
   * Forward [Activity.onRequestPermissionsResult] for [requestPermission].
   * On grant, register runs on the SDK executor; every waiting callback is invoked on the
   * main thread after register completes (or immediately with false when denied).
   */
  public fun onRequestPermissionsResult(requestCode: Int, grantResults: IntArray) {
    if (requestCode != PERMISSION_REQUEST_CODE) return
    val callbacks = synchronized(lock) {
      permissionCallbacks.toList().also { permissionCallbacks.clear() }
    }
    if (callbacks.isEmpty()) return
    val deliver: (Boolean) -> Unit = { granted -> callbacks.forEach { it(granted) } }
    val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
    markPermissionRequested()
    if (granted) {
      registerAfterPermissionGrant(deliver)
    } else {
      // Deny still reports OS permission when a Subscription already exists; never mark Inactive.
      reportPermissionIfSubscribed()
      deliver(false)
    }
  }

  /**
   * Record that the OS permission prompt completed and report the current permission
   * on an existing Subscription. Does not show a prompt and does not register a
   * Subscription. Hosts that run their own permission request (for example React Native)
   * call this after the prompt so ComRaid still receives grant or deny.
   */
  public fun reportNotificationPermission() {
    if (runtime == null) return
    markPermissionRequested()
    reportPermissionIfSubscribed()
  }

  /**
   * Fetches the FCM token and registers (or refreshes) a Subscription on the SDK executor.
   * Returns immediately; [onComplete] is delivered on the main thread.
   * Call after notification permission is granted, or use [requestPermission].
   */
  public fun register(onComplete: (Result<Unit>) -> Unit) {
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
  public suspend fun register() {
    suspendCancellableCoroutine { continuation ->
      register { result ->
        result.fold(
          onSuccess = { continuation.resume(Unit) },
          onFailure = { continuation.resumeWithException(it) }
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
  public fun registerBlocking() {
    if (SdkExecutors.isMainThread()) {
      throw IllegalStateException(
        "ComRaid.registerBlocking must not be called on the main thread; use register { } or suspend register()"
      )
    }
    registerBlockingInternal()
  }

  /**
   * Handles FCM token rotation. Prefer replace-token when a credential exists; otherwise register.
   */
  public fun onPushTokenRefresh() {
    val current = requireRuntime()
    val token = current.tokenProvider.currentToken()
    val subscriptionId = current.subscriptionStore.subscriptionId
    val credential = current.subscriptionStore.credential
    if (subscriptionId != null && credential != null) {
      val permission = currentPermission()
      current.api.replaceToken(subscriptionId, credential, token, resolvedProperties(current), permission)
      rememberPermissionSynced(permission)
    } else {
      val permission = currentPermission()
      val result = current.api.register(
        token = token,
        properties = resolvedProperties(current),
        subscriptionCredential = null,
        permission = permission
      )
      rememberPermissionSynced(permission)
      storeRegistration(current, result)
      current.sessionTracker.markSessionRecorded()
    }
    notifyTokenRefresh(token)
  }

  /**
   * Links this device to your user. Blocks on the network: call it off the main thread. If your server
   * detached this device, a fresh Subscription is registered and the login is tried once more.
   *
   * @param externalUserId your own ID for the user.
   * @param jwt identity token signed by your server, if your ComRaid project verifies identity.
   * @throws ComRaidException.NotReady if the device has not registered yet.
   */
  public fun login(externalUserId: String, jwt: String? = null) {
    val current = requireRuntime()
    val (subscriptionId, credential) = requireSubscription(current)
    require(externalUserId.isNotBlank()) { "external_user_id must not be blank" }
    val trimmed = externalUserId.trim()
    try {
      current.api.login(subscriptionId, credential, trimmed, jwt)
    } catch (e: ComRaidException.ApiError) {
      if (!MobileApiClient.isSubscriptionGone(e)) throw e
      replaceGoneSubscription(credential)
      val (freshId, freshCredential) = requireSubscription(current)
      current.api.login(freshId, freshCredential, trimmed, jwt)
    }
    current.subscriptionStore.setExternalUserId(trimmed)
    // The Contact may change (an anonymous one merging into a known one): let the server decide again.
    current.inApp.reset()
    synchronized(lock) {
      runtime = runtime?.copy(externalUserId = trimmed)
    }
  }

  /**
   * Unlinks your user, then registers a fresh Subscription for this device. Blocks on the network:
   * call it off the main thread. Also works when your server already detached this device.
   *
   * @throws ComRaidException.NotReady if the device has not registered yet.
   */
  public fun logout() {
    val current = requireRuntime()
    val (subscriptionId, credential) = requireSubscription(current)
    try {
      current.api.logout(subscriptionId, credential)
    } catch (e: ComRaidException.ApiError) {
      if (!MobileApiClient.isSubscriptionGone(e)) throw e
      // Already unlinked on the server: only the fresh Subscription is left to do.
      replaceGoneSubscription(credential)
      return
    }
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
  public fun liveActivities(): List<ComRaidLiveActivity> {
    val context = applicationContext ?: return emptyList()
    return LiveUpdateNotifier.active(context)
  }

  /**
   * End a showing Live activity from the app. It disappears at once and stays off this device (later
   * updates for it are ignored); ComRaid is told it ended here, in the background, so the server stops
   * sending to this device. Returns false when it is not showing. The activity itself goes on for the
   * Contact's other devices until your server ends it.
   */
  public fun endLiveActivity(activityId: String): Boolean {
    val context = applicationContext ?: return false
    if (LiveUpdateNotifier.active(context).none { it.id == activityId }) return false
    LiveUpdateNotifier.cancel(context, activityId)
    LiveUpdateDismissal.remember(context, activityId)
    // WorkManager retries it until it gets through, so it does not depend on the SDK runtime being up.
    runCatching { LiveUpdateReports.schedule(context, activityId, "ended") }
    return true
  }

  /** Stops push for this Subscription. Blocks on the network: call it off the main thread. */
  public fun optOut() {
    val current = requireRuntime()
    val (subscriptionId, credential) = requireSubscription(current)
    current.api.optOut(subscriptionId, credential, channel = "push")
  }

  /** Turns push back on after [optOut]. Blocks on the network: call it off the main thread. */
  public fun optIn() {
    val current = requireRuntime()
    val (subscriptionId, credential) = requireSubscription(current)
    current.api.optIn(subscriptionId, credential, channel = "push")
  }

  /**
   * Opt this Contact out of In-app messages (the `in_app` channel, independent of push).
   * Cached messages stop showing immediately. Like [optOut], call it off the main thread.
   */
  public fun optOutInApp() {
    val current = requireRuntime()
    val (subscriptionId, credential) = requireSubscription(current)
    current.api.optOut(subscriptionId, credential, channel = "in_app")
    current.inApp.clearLocalState()
  }

  /** Opt this Contact back in to In-app messages. Like [optOut], call it off the main thread. */
  public fun optInInApp() {
    val current = requireRuntime()
    val (subscriptionId, credential) = requireSubscription(current)
    current.api.optIn(subscriptionId, credential, channel = "in_app")
  }

  /**
   * Draw In-app messages yourself. While a presenter is set the SDK draws nothing: you receive
   * the message and a handle, and report `impression()`, `clicked(buttonId)` and `dismissed()`.
   * Pass null to go back to the SDK's layouts.
   */
  public fun setInAppMessagePresenter(presenter: InAppMessagePresenter?) {
    inApp.setPresenter(presenter)
  }

  /** Observe In-app messages being displayed, clicked and dismissed. */
  public fun addInAppMessageListener(listener: InAppMessageListener) {
    inApp.addListener(listener)
  }

  /** Removes a listener added with [addInAppMessageListener]. */
  public fun removeInAppMessageListener(listener: InAppMessageListener) {
    inApp.removeListener(listener)
  }

  /**
   * Set a local trigger. Triggers stay on the device and are passed to your presenter; they do
   * not decide which message shows.
   */
  public fun addTrigger(key: String, value: String) {
    inApp.addTrigger(key, value)
  }

  /** Sets several local triggers at once. See [addTrigger]. */
  public fun addTriggers(triggers: Map<String, String>) {
    inApp.addTriggers(triggers)
  }

  /** Removes one local trigger. */
  public fun removeTrigger(key: String) {
    inApp.removeTrigger(key)
  }

  /** Removes all local triggers. */
  public fun clearTriggers() {
    inApp.clearTriggers()
  }

  /** The local triggers set at the moment. */
  public fun getTriggers(): Map<String, String> = inApp.triggers()

  /** Pause or resume showing In-app messages on this device. Messages wait while paused. */
  public fun setInAppMessagesPaused(paused: Boolean) {
    inApp.setPaused(paused)
  }

  /** Whether In-app messages are paused. See [setInAppMessagesPaused]. */
  public fun isInAppMessagesPaused(): Boolean = inApp.isPaused()

  /**
   * Override automatically collected Properties for subsequent register / token /
   * session calls. Null fields keep the auto-collected value.
   */
  public fun setDeviceProperties(properties: DeviceProperties) {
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
  public fun setAttributes(attributes: Map<String, Any?>) {
    val current = requireRuntime()
    current.externalUserId ?: throw ComRaidException.NotReady()
    val (subscriptionId, credential) = requireSubscription(current)
    current.api.upsertAttributes(subscriptionId, credential, attributes)
  }

  /**
   * Enqueue a delivered ACK and flush it on the SDK's background thread, so any thread may call it.
   * Returns false when ids are blank.
   */
  public fun acknowledgeDelivered(deliveryId: String, attributionToken: String): Boolean {
    val current = requireRuntime()
    if (deliveryId.isBlank() || attributionToken.isBlank()) return false
    current.ackQueue.enqueueFromPayload(
      AckKind.DELIVERED,
      mapOf(
        "cr_delivery_id" to deliveryId.trim(),
        "cr_attribution_token" to attributionToken.trim()
      )
    )
    current.ackQueue.flushAsync()
    return true
  }

  /** Enqueue an opened ACK (optional action button id) and flush it on the SDK's background thread. */
  public fun acknowledgeOpened(deliveryId: String, attributionToken: String, actionId: String? = null): Boolean {
    val current = requireRuntime()
    if (deliveryId.isBlank() || attributionToken.isBlank()) return false
    current.ackQueue.enqueueFromPayload(
      AckKind.OPENED,
      mapOf(
        "cr_delivery_id" to deliveryId.trim(),
        "cr_attribution_token" to attributionToken.trim()
      ),
      actionId = actionId
    )
    current.ackQueue.flushAsync()
    return true
  }

  /** Flush any durable ACK backlog (safe to call from Application.onCreate). */
  public fun flushAcks() {
    runtime?.ackQueue?.flushAsync()
  }

  /** Test seam: flush the ACK queue on the calling thread so a test can assert on the requests. */
  @VisibleForTesting
  internal fun flushAcksForTests() {
    runtime?.ackQueue?.flush()
  }

  /**
   * Posts a Local notification immediately. Reusing [ComRaidNotification.id] replaces the shown
   * notification for that id and cancels any pending schedule with the same id.
   *
   * @throws ComRaidException.InvalidSchedule if id, title, body, or actions are invalid, or a
   *   pinned duration is out of range.
   */
  public fun presentLocalNotification(notification: ComRaidNotification) {
    val current = requireRuntime()
    val ctx = applicationContext ?: throw ComRaidException.NotConfigured()
    LocalSchedules.validateContent(notification)
    if (notification.pinned &&
      notification.pinnedDurationMillis !in 1..ComRaidNotification.MAX_PINNED_DURATION_MILLIS
    ) {
      throw ComRaidException.InvalidSchedule("pinnedDurationMillis must be positive and at most 24 hours")
    }
    current.scheduler?.cancel(notification.id)
    current.scheduleStore?.remove(notification.id)
    val configuration = current.configuration
    NotificationChannels.ensureDefault(ctx, configuration)
    val channelId = notification.channelId ?: configuration.defaultChannelId
    LocalNotifications.showDue(ctx, notification, channelId, configuration.smallIconResourceId, clock())
  }

  /**
   * Schedules a Local notification. It survives a restart.
   *
   * @throws ComRaidException.InvalidSchedule if id, title, body, or actions are invalid, the time is
   *   not in the future, or a pinned duration is out of range.
   * @throws ComRaidException.ExactAlarmUnavailable if an exact time is required but not allowed.
   */
  public fun schedule(request: ComRaidScheduleRequest): ComRaidScheduleResult = schedules().schedule(request)

  /**
   * Starts a timer that posts a Local notification when it ends. With [showCountdown] a live
   * countdown notification shows while it runs (at most 24 hours), drawn as [countdownStyle] says.
   * With [CountdownStyle.RIGHT_SIDE] the countdown itself rests at 00:00, and no second notification
   * is posted when it ends.
   */
  public fun startTimer(
    notification: ComRaidNotification,
    durationMillis: Long,
    precision: SchedulePrecision = SchedulePrecision.INEXACT,
    fallbackPolicy: FallbackPolicy = FallbackPolicy.FAIL,
    showCountdown: Boolean = false,
    countdownStyle: CountdownStyle = CountdownStyle.TOP
  ): ComRaidScheduleResult {
    LocalSchedules.validateTimer(durationMillis, showCountdown)
    return schedules().startTimer(notification, durationMillis, precision, fallbackPolicy, showCountdown, countdownStyle)
  }

  /**
   * Pauses a running timer and keeps the time left.
   *
   * @throws ComRaidException.TimerNotFound if there is no timer with [id].
   * @throws ComRaidException.TimerNotPaused if the timer is not running.
   */
  public fun pauseTimer(id: String): ComRaidTimer = schedules().pauseTimer(id)

  /**
   * Continues a paused timer.
   *
   * @throws ComRaidException.TimerNotFound if there is no timer with [id].
   * @throws ComRaidException.TimerNotPaused if the timer is not paused.
   */
  public fun resumeTimer(id: String): ComRaidTimer = schedules().resumeTimer(id)

  /** Cancels a timer and removes its countdown. Does nothing if there is no timer with [id]. */
  public fun cancelTimer(id: String) {
    schedules().cancelTimer(id)
  }

  /** Timers on this device, including paused, cancelled and completed ones. */
  public fun timers(): List<ComRaidTimer> = schedules().timers()

  /** Cancels a pending Local notification or timer and removes it if it is already showing. */
  public fun cancel(id: String) {
    schedules().cancel(id)
  }

  /** Local notifications that are scheduled and not yet shown. */
  public fun pendingSchedules(): List<ComRaidScheduleRequest> = schedules().pending()

  /** Puts notifications and timers back after a restart or clock change. Nothing happens before [configure]. */
  internal fun restore() {
    val current = runtime ?: return
    schedules(current).restore()
  }

  internal fun markDelivered(id: String) {
    runtime?.scheduleStore?.remove(id)
    runtime?.timerStore?.markCompleted(id)
  }

  private fun schedules(current: SdkRuntime = requireRuntime()) =
    LocalSchedules(current, { applicationContext }, clock, dueNotifierForTests)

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
      val permission = currentPermission()
      val result = current.api.register(
        token = token,
        properties = resolvedProperties(current),
        subscriptionCredential = current.subscriptionStore.credential,
        permission = permission
      )
      storeRegistration(current, result)
      current.sessionTracker.markSessionRecorded()
      rememberPermissionSynced(permission)
    } catch (e: Exception) {
      reporter.throwable(Operations.REGISTER, e)
      throw e
    }
    reporter.success(Operations.REGISTER)
  }

  /**
   * Saves what register returned. A Subscription id other than the stored one starts out anonymous, so the
   * previous user is forgotten here: only the app may link a user again, with [login].
   */
  private fun storeRegistration(current: SdkRuntime, result: MobileApiClient.RegisterResult) {
    val previousId = current.subscriptionStore.subscriptionId
    if (!previousId.isNullOrBlank() && previousId != result.subscriptionId) {
      current.subscriptionStore.setExternalUserId(null)
      synchronized(lock) {
        runtime = runtime?.copy(externalUserId = null)
      }
      // The next user must not see, or acknowledge, the previous user's messages.
      current.inApp.reset()
    }
    current.subscriptionStore.save(result.subscriptionId, result.credential)
  }

  /**
   * Registers a fresh Subscription after the server refused [goneCredential]. Local state changes only once
   * that worked. Does nothing when another call has already replaced it.
   */
  private fun replaceGoneSubscription(goneCredential: String) {
    synchronized(recoveryLock) {
      if (requireRuntime().subscriptionStore.credential != goneCredential) return
      registerBlockingInternal()
    }
  }

  private fun diagnostics(): DiagnosticsReporter = Diag.forContext(applicationContext)

  private fun requireRuntime(): SdkRuntime = runtime ?: throw ComRaidException.NotConfigured()

  private fun requireSubscription(current: SdkRuntime): Pair<String, String> {
    val subscriptionId = current.subscriptionStore.subscriptionId
    val credential = current.subscriptionStore.credential
    if (subscriptionId.isNullOrBlank() || credential.isNullOrBlank()) {
      throw ComRaidException.NotReady()
    }
    return subscriptionId to credential
  }

  private fun resolvedProperties(current: SdkRuntime): DeviceProperties =
    mergeDeviceProperties(current.deviceInfoProvider.collect(), current.deviceProperties)

  private fun currentPermission(): NotificationPermissionState? {
    val context = applicationContext ?: return null
    return NotificationPermission.read(context)
  }

  private fun rememberPermissionSynced(permission: NotificationPermissionState?) {
    val context = applicationContext ?: return
    if (permission == null) return
    PermissionSyncStore(context).rememberSynced(permission)
  }

  private fun permissionChangedSinceLastSync(): Boolean {
    val context = applicationContext ?: return false
    val current = NotificationPermission.read(context)
    val last = PermissionSyncStore(context).lastSynced() ?: return true
    return current != last
  }

  private fun markPermissionRequested() {
    val context = applicationContext ?: return
    PermissionSyncStore(context).markPermissionRequested()
  }

  /** Report current OS permission on an existing Subscription without creating one or marking Inactive. */
  private fun reportPermissionIfSubscribed() {
    val current = runtime ?: return
    val credential = current.subscriptionStore.credential
    if (current.subscriptionStore.subscriptionId.isNullOrBlank() || credential.isNullOrBlank()) return
    SdkExecutors.worker.execute {
      runCatching {
        val latest = runtime ?: return@runCatching
        val cred = latest.subscriptionStore.credential ?: return@runCatching
        val permission = currentPermission()
        val result = latest.api.register(
          token = latest.tokenProvider.currentToken(),
          properties = resolvedProperties(latest),
          subscriptionCredential = cred,
          permission = permission
        )
        storeRegistration(latest, result)
        rememberPermissionSynced(permission)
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
        reporter = Diag.forContext(context)
      )
    }
  }

  private fun onAppBackground() {
    runtime?.sessionTracker?.onBackground()
  }

  private fun onAppForeground(async: Boolean) {
    val current = runtime ?: return
    retryDirtyTokenRefresh()
    // In-app messages are fetched on every foreground, independent of the session debounce below.
    current.inApp.onForeground()
    val sessionDue = current.sessionTracker.shouldRecordSession()
    val permissionChanged = permissionChangedSinceLastSync()
    // Permission sync is independent of the ~30 minute session debounce.
    if (!sessionDue && !permissionChanged) return
    val subscriptionId = current.subscriptionStore.subscriptionId
    val credential = current.subscriptionStore.credential
    if (subscriptionId.isNullOrBlank() || credential.isNullOrBlank()) return
    val work = {
      val reporter = diagnostics()
      runCatching {
        val latest = runtime ?: return@runCatching
        val id = latest.subscriptionStore.subscriptionId ?: return@runCatching
        val cred = latest.subscriptionStore.credential ?: return@runCatching
        val permission = currentPermission()
        if (sessionDue) {
          try {
            latest.api.session(id, cred, resolvedProperties(latest), permission)
          } catch (e: ComRaidException.ApiError) {
            if (!MobileApiClient.isSubscriptionGone(e)) throw e
            // Registering counts as this foreground's session.
            replaceGoneSubscription(cred)
            return@runCatching
          }
          latest.sessionTracker.markSessionRecorded()
          rememberPermissionSynced(permission)
          reporter.success(Operations.SESSION)
        } else if (permissionChangedSinceLastSync()) {
          val token = latest.tokenProvider.currentToken()
          val result = latest.api.register(
            token = token,
            properties = resolvedProperties(latest),
            subscriptionCredential = cred,
            permission = permission
          )
          storeRegistration(latest, result)
          rememberPermissionSynced(permission)
        }
      }.onFailure {
        if (sessionDue) reporter.throwable(Operations.SESSION, it)
      }
    }
    if (async) {
      thread(name = "comraid-session", isDaemon = true) { work() }
    } else {
      work()
    }
  }

  private class InMemoryAckQueueStoreForTests : AckQueueStore {
    private val map = mutableMapOf<String, String>()
    override fun get(key: String): String? = map[key]
    override fun set(key: String, value: String) {
      map[key] = value
    }
  }
}
