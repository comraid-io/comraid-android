package com.comraid.android.internal

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import com.comraid.android.ComRaid

/**
 * Holds no data. Android creates it before the host's `Application.onCreate`, which is the only
 * moment early enough to see every Activity, whenever the host gets round to configuring the SDK.
 */
internal class ComraidInitProvider : ContentProvider() {
  override fun onCreate(): Boolean {
    context?.applicationContext?.let { ComRaid.watchActivities(it) }
    return true
  }

  override fun query(
    uri: Uri,
    projection: Array<out String>?,
    selection: String?,
    selectionArgs: Array<out String>?,
    sortOrder: String?
  ): Cursor? = null

  override fun getType(uri: Uri): String? = null

  override fun insert(uri: Uri, values: ContentValues?): Uri? = null

  override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

  override fun update(
    uri: Uri,
    values: ContentValues?,
    selection: String?,
    selectionArgs: Array<out String>?
  ): Int = 0
}
