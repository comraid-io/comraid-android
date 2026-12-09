package com.comraid.android.internal.diagnostics

/**
 * Scrub-at-write. Only allowlisted, pattern-validated values may reach storage or the wire.
 * Anything that fails validation is replaced by a constant, never partially kept.
 */
internal object Scrubber {
  const val MAX_STRING = 64
  const val UNKNOWN = "unknown"
  const val MAX_COUNT = 1_000_000

  private val IDENT = Regex("^[a-z][a-z0-9_]{1,31}$")
  private val DIM = Regex("^[A-Za-z0-9][A-Za-z0-9 ._+\\-]{0,63}$")
  private val LONG_RUN = Regex("[A-Za-z0-9_\\-]{24,}")

  /** Operation wire string, or null when invalid (the record is dropped). */
  fun operation(raw: String?): String? = raw?.takeIf { IDENT.matches(it) }

  fun errorClass(raw: String?): String = raw?.takeIf { IDENT.matches(it) } ?: UNKNOWN

  fun httpStatus(raw: Int?): Int? = raw?.takeIf { it in 100..599 }

  fun count(raw: Long): Long = raw.coerceIn(0L, MAX_COUNT.toLong())

  /** Dimension value: short, printable, and not shaped like a token / JWT / id / email. */
  fun dim(raw: String?, lowercase: Boolean = false): String {
    val value = raw?.trim() ?: return UNKNOWN
    if (value.isEmpty() || value.length > MAX_STRING) return UNKNOWN
    if (!DIM.matches(value)) return UNKNOWN
    if (LONG_RUN.containsMatchIn(value)) return UNKNOWN
    val lower = value.lowercase()
    if (lower.startsWith("eyj") || lower.startsWith("cr_") || lower.startsWith("bearer")) return UNKNOWN
    return if (lowercase) lower else value
  }

  fun dims(d: Dims): Dims = Dims(
    sdkVersion = dim(d.sdkVersion),
    androidVersion = dim(d.androidVersion),
    manufacturer = dim(d.manufacturer, lowercase = true),
    model = dim(d.model),
    appVersion = dim(d.appVersion),
  )
}
