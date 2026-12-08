package dev.lomio.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import org.robolectric.Robolectric

/**
 * A stand-in for the document the system file picker hands back: one file behind a content URI that
 * can be read, written and deleted through `DocumentsContract`.
 */
class FakeDocuments : ContentProvider() {
  lateinit var file: File

  /** A provider is free not to support deleting. */
  var refusesDelete = false

  /** The `ContentResolver.call` methods asked of this provider, in order. */
  val calls = mutableListOf<String>()

  override fun onCreate() = true

  override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
    if (!file.exists()) throw FileNotFoundException(uri.toString())
    return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
  }

  override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
    calls += method
    if (method == DELETE) {
      if (refusesDelete) throw UnsupportedOperationException("delete not supported")
      file.delete()
    }
    return null
  }

  override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? = null

  override fun getType(uri: Uri): String? = null

  override fun insert(uri: Uri, values: ContentValues?): Uri? = null

  override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0

  override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

  companion object {
    const val DELETE = "android:deleteDocument"
    private const val AUTHORITY = "dev.lomio.test.documents"
    val URI: Uri = Uri.parse("content://$AUTHORITY/document/export")

    /** Registers a provider whose one document is [file]. */
    fun register(file: File): FakeDocuments =
      Robolectric.buildContentProvider(FakeDocuments::class.java).create(AUTHORITY).get().also { it.file = file }
  }
}
