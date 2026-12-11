package com.comraid.android.internal.diagnostics

import com.comraid.android.internal.HttpRequest
import com.comraid.android.internal.HttpResponse
import com.comraid.android.internal.HttpTransport
import java.util.concurrent.Executor

internal class MemKv : DiagnosticsKeyValueStore {
  val map = mutableMapOf<String, String>()
  override fun get(key: String) = map[key]
  override fun set(key: String, value: String) {
    map[key] = value
  }
  override fun remove(key: String) {
    map.remove(key)
  }
  fun dump(): String = map.values.joinToString("\n")
}

internal class FakeTransport : HttpTransport {
  val requests = mutableListOf<HttpRequest>()
  var response: () -> HttpResponse = { HttpResponse(202, """{"accepted":1}""") }
  var throwable: Throwable? = null
  override fun execute(request: HttpRequest): HttpResponse {
    requests += request
    throwable?.let { throw it }
    return response()
  }
}

internal val DirectExecutor = Executor { it.run() }

internal class Fixture(
  val kv: MemKv = MemKv(),
  val transport: FakeTransport = FakeTransport(),
  var now: Long = 1_700_000_000_000L,
  val dims: Dims = Dims("0.1.0", "14", "samsung", "SM-S918B", "2.4.1"),
  var scheduled: MutableList<Long> = mutableListOf()
) {
  val settings = DiagnosticsSettings(kv)
  val storage = DiagnosticsStorage(kv)
  val recorder = DiagnosticsRecorder(
    settings,
    storage,
    { dims },
    "0.1.0",
    { now },
    DirectExecutor,
    { scheduled += it },
    15 * 60_000L
  )
  var ids = 0
  val uploader = DiagnosticsUploader(
    settings,
    storage,
    { DiagnosticsEndpoint("cr_app_pub", transport) },
    "0.1.0",
    { now },
    { "batch-${ids++}" }
  )
  fun state() = storage.read { it.toJson() }.let { DiagnosticsState.fromJson(it) }
}
