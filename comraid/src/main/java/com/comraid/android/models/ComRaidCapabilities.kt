@file:Suppress("unused") // public API: called by host apps

package com.comraid.android.models

/** What this device currently allows. Read it again when your app returns to the screen. */
public data class ComRaidCapabilities(val notificationsEnabled: Boolean, val exactAlarmsAvailable: Boolean)
