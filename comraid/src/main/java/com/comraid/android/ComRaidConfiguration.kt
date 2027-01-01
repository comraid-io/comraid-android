@file:Suppress("unused") // public API: called by host apps

package com.comraid.android

public class ComRaidConfiguration(
  /** Publishable App ID (`cr_app_…`). Required for mobile API authentication. */
  public val appId: String,

  /** API base URL. Defaults to the hosted ComRaid API. */
  public val apiBaseUrl: String = DEFAULT_API_BASE_URL,

  public val defaultChannelId: String = "comraid.general",

  public val defaultChannelName: String = "General",

  public val smallIconResourceId: Int,

  /**
   * Whether a push shows by itself while the app is open. Not set (`null`, the default): it shows,
   * unless the app added a foreground message listener, which then decides what to show.
   * `true` always shows it, `false` never does. `presentNotification`, Local notifications and
   * pushes that arrive while the app is not open ignore this setting.
   */
  public val displayForegroundNotifications: Boolean? = null,

  /** Optional ARGB accent color for SDK-drawn notifications (small icon and action tint). */
  public val accentColor: Int? = null,

  /**
   * Importance of the default channel: `min`, `low`, `default` or `high` (heads-up, the default).
   * Android fixes a channel's importance when it is first created, so this only affects new installs.
   */
  public val defaultChannelImportance: String = DEFAULT_CHANNEL_IMPORTANCE,

  /**
   * Sound of the default channel: `default` (system sound), `none`, or the name of a `res/raw` file.
   * Fixed by Android when the channel is first created.
   */
  public val defaultChannelSound: String = DEFAULT_CHANNEL_SOUND
) {
  public fun toBuilder(): Builder = Builder(appId, smallIconResourceId)
    .apiBaseUrl(apiBaseUrl)
    .defaultChannelId(defaultChannelId)
    .defaultChannelName(defaultChannelName)
    .displayForegroundNotifications(displayForegroundNotifications)
    .accentColor(accentColor)
    .defaultChannelImportance(defaultChannelImportance)
    .defaultChannelSound(defaultChannelSound)

  override fun equals(other: Any?): Boolean = other is ComRaidConfiguration &&
    appId == other.appId &&
    apiBaseUrl == other.apiBaseUrl &&
    defaultChannelId == other.defaultChannelId &&
    defaultChannelName == other.defaultChannelName &&
    smallIconResourceId == other.smallIconResourceId &&
    displayForegroundNotifications == other.displayForegroundNotifications &&
    accentColor == other.accentColor &&
    defaultChannelImportance == other.defaultChannelImportance &&
    defaultChannelSound == other.defaultChannelSound

  override fun hashCode(): Int {
    var result = appId.hashCode()
    result = 31 * result + apiBaseUrl.hashCode()
    result = 31 * result + defaultChannelId.hashCode()
    result = 31 * result + defaultChannelName.hashCode()
    result = 31 * result + smallIconResourceId
    result = 31 * result + displayForegroundNotifications.hashCode()
    result = 31 * result + (accentColor ?: 0)
    result = 31 * result + defaultChannelImportance.hashCode()
    result = 31 * result + defaultChannelSound.hashCode()
    return result
  }

  override fun toString(): String = "ComRaidConfiguration(appId=$appId, apiBaseUrl=$apiBaseUrl, defaultChannelId=$defaultChannelId, " +
    "defaultChannelName=$defaultChannelName, smallIconResourceId=$smallIconResourceId, " +
    "displayForegroundNotifications=$displayForegroundNotifications, accentColor=$accentColor, " +
    "defaultChannelImportance=$defaultChannelImportance, defaultChannelSound=$defaultChannelSound)"

  public class Builder(private val appId: String, private val smallIconResourceId: Int) {
    private var apiBaseUrl: String = DEFAULT_API_BASE_URL
    private var defaultChannelId: String = "comraid.general"
    private var defaultChannelName: String = "General"
    private var displayForegroundNotifications: Boolean? = null
    private var accentColor: Int? = null
    private var defaultChannelImportance: String = DEFAULT_CHANNEL_IMPORTANCE
    private var defaultChannelSound: String = DEFAULT_CHANNEL_SOUND

    public fun apiBaseUrl(value: String): Builder = apply { apiBaseUrl = value }
    public fun defaultChannelId(value: String): Builder = apply { defaultChannelId = value }
    public fun defaultChannelName(value: String): Builder = apply { defaultChannelName = value }
    public fun displayForegroundNotifications(value: Boolean?): Builder = apply { displayForegroundNotifications = value }
    public fun accentColor(value: Int?): Builder = apply { accentColor = value }
    public fun defaultChannelImportance(value: String): Builder = apply { defaultChannelImportance = value }
    public fun defaultChannelSound(value: String): Builder = apply { defaultChannelSound = value }

    public fun build(): ComRaidConfiguration = ComRaidConfiguration(
      appId = appId,
      apiBaseUrl = apiBaseUrl,
      defaultChannelId = defaultChannelId,
      defaultChannelName = defaultChannelName,
      smallIconResourceId = smallIconResourceId,
      displayForegroundNotifications = displayForegroundNotifications,
      accentColor = accentColor,
      defaultChannelImportance = defaultChannelImportance,
      defaultChannelSound = defaultChannelSound
    )
  }

  public companion object {
    public const val DEFAULT_API_BASE_URL: String = "https://api.comraid.io"
    private const val DEFAULT_CHANNEL_IMPORTANCE: String = "high"
    private const val DEFAULT_CHANNEL_SOUND: String = "default"
  }
}
