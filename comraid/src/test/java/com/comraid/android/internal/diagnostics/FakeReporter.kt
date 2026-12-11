package com.comraid.android.internal.diagnostics

/** Captures every outcome reported by SDK components, in order. */
internal class FakeReporter : DiagnosticsReporter {
  data class Event(val operation: String, val errorClass: String?, val httpStatus: Int?) {
    val success get() = errorClass == null
    override fun toString() = if (success) "$operation:ok" else "$operation:$errorClass${httpStatus?.let { "/$it" } ?: ""}"
  }

  val events: MutableList<Event> = java.util.Collections.synchronizedList(mutableListOf())

  override fun success(operation: String) {
    events += Event(operation, null, null)
  }

  override fun failure(operation: String, errorClass: String, httpStatus: Int?) {
    events += Event(operation, errorClass, httpStatus)
  }

  override fun throwable(operation: String, t: Throwable) {
    // Same mapping as the production reporter: type only, never the message.
    val ec =
      (t as? com.comraid.android.models.ComRaidException.ApiError)?.let {
        it.errorClass ?: it.httpStatus?.let(ErrorClassifier::classifyHttp)
      }
        ?: ErrorClassifier.classify(t)
    events += Event(operation, ec, (t as? com.comraid.android.models.ComRaidException.ApiError)?.httpStatus)
  }

  fun of(operation: String) = events.filter { it.operation == operation }
  fun summary(operation: String) = of(operation).map { it.toString() }
}
