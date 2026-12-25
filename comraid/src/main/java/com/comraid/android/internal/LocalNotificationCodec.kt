package com.comraid.android.internal

import com.comraid.android.models.ComRaidNotificationAction
import org.json.JSONArray
import org.json.JSONObject

/** JSON for Local notification action lists, shared by stores and alarm extras. */
internal object LocalNotificationCodec {
  fun encodeActions(actions: List<ComRaidNotificationAction>): JSONArray {
    val array = JSONArray()
    actions.forEach { action ->
      array.put(
        JSONObject().apply {
          put("id", action.id)
          put("text", action.text)
          action.icon?.let { put("icon", it) }
        }
      )
    }
    return array
  }

  fun decodeActions(array: JSONArray?): List<ComRaidNotificationAction> {
    if (array == null) return emptyList()
    return buildList {
      for (i in 0 until array.length()) {
        val obj = array.optJSONObject(i) ?: continue
        add(
          ComRaidNotificationAction(
            id = obj.optString("id"),
            text = obj.optString("text"),
            icon = obj.optString("icon").takeIf { it.isNotBlank() && it != "null" }
          )
        )
      }
    }
  }

  fun encodeActionsJson(actions: List<ComRaidNotificationAction>): String? =
    if (actions.isEmpty()) null else encodeActions(actions).toString()

  fun decodeActionsJson(raw: String?): List<ComRaidNotificationAction> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching { decodeActions(JSONArray(raw)) }.getOrDefault(emptyList())
  }
}
