package com.comraid.android.internal

import com.comraid.android.BuildConfig

/**
 * Library version sent as `sdk_version` and in the `User-Agent` / `X-ComRaid-SDK` headers.
 * Generated from `comraidVersion` in `gradle.properties` (never edit by hand).
 */
internal object SdkVersion {
  val VALUE: String = BuildConfig.SDK_VERSION
}
