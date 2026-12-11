package com.comraid.android.internal.diagnostics

import com.comraid.android.ComRaidConsent

/** Persisted consent, off-device master switch and per-device caps. Read fresh every time. */
internal class DiagnosticsSettings(private val kv: DiagnosticsKeyValueStore) {

  fun consent(): ComRaidConsent {
    val raw = kv.get(KEY_CONSENT) ?: return DEFAULT_CONSENT
    // Unrecognised persisted value: fail closed.
    return ComRaidConsent.fromWire(raw) ?: ComRaidConsent.NOT_GRANTED
  }

  fun setConsent(state: ComRaidConsent) = kv.set(KEY_CONSENT, state.wire)

  fun reportingEnabled(): Boolean = kv.get(KEY_ENABLED)?.let { it == "1" } ?: true

  fun setReportingEnabled(enabled: Boolean) = kv.set(KEY_ENABLED, if (enabled) "1" else "0")

  /** Whether anything may be stored at all. */
  fun collecting(): Boolean = reportingEnabled() && consent() != ComRaidConsent.NOT_GRANTED

  /** Whether stored data may leave the device now. */
  fun canSend(): Boolean = reportingEnabled() && consent() == ComRaidConsent.GRANTED

  fun maxRecordsPerDay(): Int = kv.get(KEY_CAP_RECORDS)?.toIntOrNull()?.coerceAtLeast(0) ?: DEFAULT_RECORDS_PER_DAY
  fun maxBatchesPerDay(): Int = kv.get(KEY_CAP_BATCHES)?.toIntOrNull()?.coerceAtLeast(0) ?: DEFAULT_BATCHES_PER_DAY

  /** Internal tuning (persisted). Not public API. */
  fun setCaps(recordsPerDay: Int, batchesPerDay: Int) {
    kv.set(KEY_CAP_RECORDS, recordsPerDay.toString())
    kv.set(KEY_CAP_BATCHES, batchesPerDay.toString())
  }

  companion object {
    /** Default per the spec: owner flagged this; host may switch to pending / not_granted. */
    val DEFAULT_CONSENT = ComRaidConsent.GRANTED
    const val DEFAULT_RECORDS_PER_DAY = 200
    const val DEFAULT_BATCHES_PER_DAY = 50
    private const val KEY_CONSENT = "consent"
    private const val KEY_ENABLED = "reporting_enabled"
    private const val KEY_CAP_RECORDS = "cap_records"
    private const val KEY_CAP_BATCHES = "cap_batches"
  }
}
