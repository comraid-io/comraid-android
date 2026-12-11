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

  public val displayForegroundNotifications: Boolean = true,

  /** Optional ARGB accent color for SDK-drawn notifications (small icon and action tint). */
  public val accentColor: Int? = null
) {
  public fun toBuilder(): Builder = Builder(appId, smallIconResourceId)
    .apiBaseUrl(apiBaseUrl)
    .defaultChannelId(defaultChannelId)
    .defaultChannelName(defaultChannelName)
    .displayForegroundNotifications(displayForegroundNotifications)
    .accentColor(accentColor)

  override fun equals(other: Any?): Boolean = other is ComRaidConfiguration &&
    appId == other.appId &&
    apiBaseUrl == other.apiBaseUrl &&
    defaultChannelId == other.defaultChannelId &&
    defaultChannelName == other.defaultChannelName &&
    smallIconResourceId == other.smallIconResourceId &&
    displayForegroundNotifications == other.displayForegroundNotifications &&
    accentColor == other.accentColor

  override fun hashCode(): Int {
    var result = appId.hashCode()
    result = 31 * result + apiBaseUrl.hashCode()
    result = 31 * result + defaultChannelId.hashCode()
    result = 31 * result + defaultChannelName.hashCode()
    result = 31 * result + smallIconResourceId
    result = 31 * result + displayForegroundNotifications.hashCode()
    result = 31 * result + (accentColor ?: 0)
    return result
  }

  override fun toString(): String = "ComRaidConfiguration(appId=$appId, apiBaseUrl=$apiBaseUrl, defaultChannelId=$defaultChannelId, " +
    "defaultChannelName=$defaultChannelName, smallIconResourceId=$smallIconResourceId, " +
    "displayForegroundNotifications=$displayForegroundNotifications, accentColor=$accentColor)"

  public class Builder(private val appId: String, private val smallIconResourceId: Int) {
    private var apiBaseUrl: String = DEFAULT_API_BASE_URL
    private var defaultChannelId: String = "comraid.general"
    private var defaultChannelName: String = "General"
    private var displayForegroundNotifications: Boolean = true
    private var accentColor: Int? = null

    public fun apiBaseUrl(value: String): Builder = apply { apiBaseUrl = value }
    public fun defaultChannelId(value: String): Builder = apply { defaultChannelId = value }
    public fun defaultChannelName(value: String): Builder = apply { defaultChannelName = value }
    public fun displayForegroundNotifications(value: Boolean): Builder = apply { displayForegroundNotifications = value }
    public fun accentColor(value: Int?): Builder = apply { accentColor = value }

    public fun build(): ComRaidConfiguration = ComRaidConfiguration(
      appId = appId,
      apiBaseUrl = apiBaseUrl,
      defaultChannelId = defaultChannelId,
      defaultChannelName = defaultChannelName,
      smallIconResourceId = smallIconResourceId,
      displayForegroundNotifications = displayForegroundNotifications,
      accentColor = accentColor
    )
  }

  public companion object {
    public const val DEFAULT_API_BASE_URL: String = "https://api.comraid.io"
  }
}
