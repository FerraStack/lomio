package dev.lomio.data

import dev.lomio.domain.SettingsJson
import dev.lomio.domain.TextFile
import dev.lomio.domain.UnreadableData
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.serialization.Serializable

/** A text file waiting to be sent; [tokens] is what it costs in the prompt of the model it was fitted to. */
@Serializable
data class DraftText(val id: String, val file: TextFile, val tokens: Int)

/**
 * Unsent text files, one app-private file each. Saved instance state is too small for their text,
 * so it keeps only the ids, and a draft restored after process death reads them back from here.
 */
class TextDraftStore(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
  fun put(file: TextFile, tokens: Int): DraftText {
    val draft = DraftText(UUID.randomUUID().toString(), file, tokens)
    dir.mkdirs()
    val target = path(draft.id)!!
    try {
      target.writeText(SettingsJson.json.encodeToString(draft))
    } catch (e: Exception) {
      target.delete()
      throw e
    }
    return draft
  }

  /**
   * Stores [file] as the draft [id] already has, written beside it and renamed over it: a failed write
   * leaves the draft it replaces as it was. Throws when it can't.
   */
  fun replace(id: String, file: TextFile, tokens: Int): DraftText {
    val target = path(id) ?: throw IOException("Not an unsent file: $id")
    val draft = DraftText(id, file, tokens)
    dir.mkdirs()
    val temp = File(dir, "$id.json.tmp")
    try {
      temp.writeText(SettingsJson.json.encodeToString(draft))
      if (!temp.renameTo(target)) throw IOException("Couldn't replace the unsent file")
    } finally {
      temp.delete()
    }
    return draft
  }

  /** The draft [id], or null when it is gone or unreadable ([UnreadableData] says why). */
  fun get(id: String): DraftText? =
    path(id)?.takeIf { it.isFile }?.let { f ->
      runCatching { SettingsJson.json.decodeFromString<DraftText>(f.readText()) }
        .onFailure { UnreadableData.record(WHAT, UnreadableData.typeOf(it)) }
        .getOrNull()
        ?.takeIf { draft -> (draft.id == id).also { same -> if (!same) UnreadableData.record(WHAT, "IdMismatch") } }
    }

  fun delete(id: String) {
    path(id)?.delete()
  }

  /** Removes drafts older than [graceMs]: nothing will restore them any more. */
  fun sweep(graceMs: Long = 24L * 3600 * 1000) {
    val cutoff = clock() - graceMs
    dir.listFiles()?.forEach { if (it.isFile && it.lastModified() < cutoff) it.delete() }
  }

  /** Only ids this store made name a file. */
  private fun path(id: String): File? = id.takeIf(ID::matches)?.let { File(dir, "$it.json") }

  private companion object {
    const val WHAT = "unsent file"
    val ID = Regex("[0-9a-f-]{36}")
  }
}
