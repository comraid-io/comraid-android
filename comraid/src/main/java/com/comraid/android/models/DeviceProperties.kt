@file:Suppress("unused") // public API: called by host apps

package com.comraid.android.models

public data class DeviceProperties(
  val appVersion: String? = null,
  val sdkVersion: String? = null,
  val model: String? = null,
  val os: String? = null,
  val osVersion: String? = null,
  val locale: String? = null,
  val timezone: String? = null,
  val language: String? = null,
  val country: String? = null,
  val extras: Map<String, Any?> = emptyMap()
)
