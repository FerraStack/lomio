package dev.lomio.ui.chat

import android.net.Uri
import android.os.Bundle
import dev.lomio.data.DraftText
import dev.lomio.data.FileRefused
import dev.lomio.domain.FileRefusal
import dev.lomio.domain.TextFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** What [Draft] needs from the outside: reading and storing attachments, and the words for what went wrong. */
internal interface DraftFiles {
  /** Copies the image at [uri] into app storage and returns the stored file's name; throws when it can't. */
  suspend fun import(uri: Uri): String

  /** The type the provider declares for [uri], or null. */
  suspend fun typeOf(uri: Uri): String?

  /** Removes an imported file nobody refers to. */
  fun discard(name: String)

  fun notAnImage(): String

  fun couldntAttach(cause: Exception): String

  /**
   * Reads the text file at [uri], cuts it to the [room] tokens left for the message's files and
   * keeps it as an unsent file; throws when it can't be attached.
   */
  suspend fun importText(uri: Uri, room: Int): DraftText

  /** The unsent file [id] kept earlier, or null when it is gone. */
  fun loadText(id: String): DraftText?

  fun discardText(id: String)

  fun couldntAttachFile(cause: Exception): String
}

/**
 * The unsent extras of the open chat: the text another app shared ([shared]), and the images
 * ([images]) and text files ([texts]) waiting for the next message. It is the one owner of all of
 * them, kept in the view model and saved with it, so a rotation, a visit to another screen or
 * process death changes nothing. Saved state holds only the files' ids; their text is on disk.
 *
 * A draft belongs to the chat it was made for. [clear] (opening any chat, sending, a second share)
 * ends it, and an image import that was started for it and finishes afterwards is thrown away
 * instead of landing in whatever draft or chat is open by then.
 */
internal class Draft(restored: Bundle?, private val files: DraftFiles, private val onError: (String) -> Unit) {
  val shared = MutableStateFlow(SharedDraft.restore(restored?.getBundle(SHARED)))
  val images = MutableStateFlow(restored?.getStringArrayList(IMAGES).orEmpty().take(MAX_IMAGES))

  val texts =
    MutableStateFlow(
      restored?.getStringArrayList(TEXTS).orEmpty().take(TextFiles.MAX_FILES).mapNotNull(files::loadText)
    )

  /** How many picks of text files are still being read. Send waits for them. */
  val reading = MutableStateFlow(0)

  /** Bumped by every [clear]; work started under one value must not touch the draft of another. */
  private var generation = 0

  /** Bumped by [cancelReading]. */
  private var textTurn = 0

  /** Ends the current draft and its attachments; what an import started earlier brings is dropped. */
  fun clear() {
    generation++
    shared.value = null
    images.value = emptyList()
    dropTexts()
  }

  private fun dropTexts() {
    cancelReading()
    texts.value.forEach { files.discardText(it.id) }
    texts.value = emptyList()
  }

  /** Gives up on the files being read (a provider that never answers must not hold Send for ever). */
  fun cancelReading() {
    textTurn++
    reading.value = 0
  }

  fun removeText(id: String) {
    if (texts.value.none { it.id == id }) return
    texts.update { list -> list.filterNot { it.id == id } }
    files.discardText(id)
  }

  /**
   * Reads [uris] as text files for the next message, into the [budget] of tokens all its files
   * share. Each step that waits re-checks that the draft it started for is still the current one.
   */
  suspend fun attachTexts(uris: List<Uri>, budget: Int) {
    val owner = generation
    val turn = textTurn
    fun current() = owner == generation && turn == textTurn
    reading.update { it + 1 }
    try {
      for (uri in uris) {
        if (texts.value.size >= TextFiles.MAX_FILES) {
          onError(files.couldntAttachFile(FileRefused(FileRefusal.TOO_MANY, "")))
          return
        }
        val draft =
          try {
            files.importText(uri, budget - texts.value.sumOf { it.tokens })
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            if (!current()) return
            onError(files.couldntAttachFile(e))
            continue
          }
        if (!current()) {
          files.discardText(draft.id)
          return
        }
        // Another pick may have landed while this one was read.
        val full = texts.value.size >= TextFiles.MAX_FILES
        // A very large context has tokens for more than one message's row may hold.
        val noRoom =
          texts.value.sumOf { it.tokens } + draft.tokens > budget ||
            !TextFiles.fitOneMessage(texts.value.map { it.file } + draft.file)
        if (full || noRoom) {
          files.discardText(draft.id)
          val reason = if (full) FileRefusal.TOO_MANY else FileRefusal.NO_ROOM
          onError(files.couldntAttachFile(FileRefused(reason, draft.file.name)))
          continue
        }
        texts.update { it + draft }
      }
    } finally {
      if (current()) reading.update { it - 1 }
    }
  }

  /**
   * A new draft of its own: the previous one, if any, is replaced in one step (never an empty draft
   * in between), and what an import started for it brings is dropped.
   */
  fun startShared(draft: SharedDraft) {
    generation++
    images.value = emptyList()
    dropTexts()
    shared.value = draft
  }

  /**
   * A share that is only an image: its draft (empty text, instruction chips) exists once the image
   * has landed. A refused or unreadable image leaves no draft, only the error [onError] reports.
   */
  suspend fun startSharedImage(uri: Uri) {
    clear()
    val owner = generation
    if (attach(listOf(uri), checkType = true) > 0 && owner == generation) shared.value = SharedDraft("")
  }

  fun remove(name: String) = images.update { it - name }

  /**
   * Imports [uris] as images for the next message. With [checkType] (content another app handed
   * over) only what the provider declares as an image is copied. Each step that waits re-checks
   * that the draft it started for is still the current one. Returns how many images were kept.
   */
  suspend fun attach(uris: List<Uri>, checkType: Boolean = false): Int {
    val owner = generation
    var kept = 0
    for (uri in uris) {
      if (images.value.size >= MAX_IMAGES) return kept
      if (checkType) {
        val type = try { files.typeOf(uri) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        if (owner != generation) return kept
        if (type?.startsWith("image/") != true) {
          onError(files.notAnImage())
          continue
        }
      }
      val name =
        try {
          files.import(uri)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          if (owner == generation) onError(files.couldntAttach(e))
          continue
        }
      if (owner != generation || images.value.size >= MAX_IMAGES) {
        files.discard(name)
        return kept
      }
      images.update { it + name }
      kept++
    }
    return kept
  }

  fun save(): Bundle =
    Bundle().apply {
      shared.value?.let { putBundle(SHARED, it.save()) }
      putStringArrayList(IMAGES, ArrayList(images.value))
      putStringArrayList(TEXTS, ArrayList(texts.value.map { it.id }))
    }

  companion object {
    const val MAX_IMAGES = 4
    private const val SHARED = "shared"
    private const val IMAGES = "images"
    private const val TEXTS = "texts"
  }
}
