package com.comraid.android.internal

import androidx.work.ListenableWorker.Result
import org.junit.Assert.assertEquals
import org.junit.Test

class AckFlushWorkerTest {
  private class MapStore : AckQueueStore {
    val map = mutableMapOf<String, String>()
    override fun get(key: String): String? = map[key]
    override fun set(key: String, value: String) {
      map[key] = value
    }
  }

  private fun queue(status: Int): AckQueue = AckQueue(
    apiBaseUrl = "https://api.example.com",
    store = MapStore(),
    transport = HttpTransport { HttpResponse(status, "") },
    clock = { 1_000_000L },
  )

  private fun payload() = mapOf("cr_delivery_id" to "d1", "cr_attribution_token" to "t1")

  @Test
  fun backed_off_ack_after_5xx_yields_retry() {
    val q = queue(503)
    q.enqueueFromPayload(AckKind.DELIVERED, payload())
    q.flush()
    assertEquals(Result.retry(), AckFlushWorker.resultAfterFlush(q, 0))
  }

  @Test
  fun empty_queue_after_success_yields_success() {
    val q = queue(200)
    q.enqueueFromPayload(AckKind.DELIVERED, payload())
    q.flush()
    assertEquals(Result.success(), AckFlushWorker.resultAfterFlush(q, 0))
  }

  @Test
  fun retries_are_bounded() {
    val q = queue(429)
    q.enqueueFromPayload(AckKind.DELIVERED, payload())
    q.flush()
    assertEquals(
      Result.success(),
      AckFlushWorker.resultAfterFlush(q, AckFlushWorker.MAX_RUN_ATTEMPTS),
    )
  }
}
