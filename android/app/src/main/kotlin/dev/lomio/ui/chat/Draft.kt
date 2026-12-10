package dev.lomio.ui.chat

import android.net.Uri
import android.os.Bundle
import dev.lomio.data.DraftText
import dev.lomio.data.FileRefused
import dev.lomio.data.SourceText
import dev.lomio.domain.FileRefusal
import dev.lomio.domain.TextFile
import dev.lomio.domain.TextFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
   * Reads the text file at [uri], checked and decoded, and keeps its whole front (not yet cut to any
   * room); throws when it can't be read as text. Only the read needs the share's URI grant.
   */
  suspend fun readText(uri: Uri): SourceText

  /**
   * Cuts [source] to the [room] tokens left for the message's files and keeps it as an unsent file;
   * throws when it does not fit at all.
   */
  suspend fun putText(source: SourceText, room: Int): DraftText

  /** The unsent file [id] kept earlier, or null when it is gone. */
  fun loadText(id: String): DraftText?

  fun discardText(id: String)

  /** What the model's tokenizer counts [text] as, or null when it can't answer now. */
  suspend fun countTokens(text: String): Int?

  /** Stores [file] as the unsent file [id] already has, in its place; throws when it can't. */
  suspend fun replaceText(id: String, file: TextFile, tokens: Int): DraftText

  fun couldntAttachFile(cause: Exception): String

  /** The words for an edit of the file [name] that was not saved, because of [cause]. */
  fun couldntSaveFile(name: String, cause: Exception): String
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

  /**
   * Held while a text file's room is checked and it is put in the draft, and while an edited file is
   * checked and written: the two cannot interleave, so the budget and the row cap hold for both.
   */
  private val fileLock = Mutex()

  /**
   * Text files another app shared while no model was loaded: read now, while the share's grant lasts,
   * and fitted by [placeHeld] once a model is loaded. Kept in memory only, so a process death before
   * then drops them.
   */
  private val held = mutableListOf<SourceText>()

  /** Ends the current draft and its attachments; what an import started earlier brings is dropped. */
  fun clear() {
    generation++
    shared.value = null
    images.value = emptyList()
    dropTexts()
  }

  private fun dropTexts() {
    cancelReading()
    held.clear()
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

  /** Whether text files are waiting to be fitted once a model is loaded. */
  fun hasHeld(): Boolean = held.isNotEmpty()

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
        if (!current()) return
        if (texts.value.size >= TextFiles.MAX_FILES) {
          onError(files.couldntAttachFile(FileRefused(FileRefusal.TOO_MANY, "")))
          return
        }
        val source =
          try {
            files.readText(uri)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            if (current()) onError(files.couldntAttachFile(e))
            continue
          }
        addText(source, budget, ::current)
      }
    } finally {
      if (current()) reading.update { it - 1 }
    }
  }

  /**
   * Reads a text file that another app shared while no model is loaded, and holds it until
   * [placeHeld] fits it. Its read is the only step that needs the share's URI grant.
   */
  suspend fun holdText(uri: Uri) {
    val owner = generation
    val turn = textTurn
    fun current() = owner == generation && turn == textTurn
    reading.update { it + 1 }
    try {
      val source =
        try {
          files.readText(uri)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          if (current()) onError(files.couldntAttachFile(e))
          return
        }
      if (current()) held += source
    } finally {
      if (current()) reading.update { it - 1 }
    }
  }

  /**
   * Fits the files [holdText] kept into the [budget] of tokens, now that a model is loaded. A file
   * placed is taken out of the hold, so none is added twice.
   */
  suspend fun placeHeld(budget: Int) {
    if (held.isEmpty()) return
    val owner = generation
    val turn = textTurn
    fun current() = owner == generation && turn == textTurn
    val pending = held.toList()
    held.clear()
    reading.update { it + 1 }
    try {
      for (source in pending) {
        if (!current()) return
        if (texts.value.size >= TextFiles.MAX_FILES) {
          onError(files.couldntAttachFile(FileRefused(FileRefusal.TOO_MANY, source.name)))
          return
        }
        addText(source, budget, ::current)
      }
    } finally {
      if (current()) reading.update { it - 1 }
    }
  }

  /** Fits [source] into the room [budget] leaves for the message's files, and adds it unless the draft has ended. */
  private suspend fun addText(source: SourceText, budget: Int, current: () -> Boolean) {
    val draft =
      try {
        files.putText(source, budget - texts.value.sumOf { it.tokens })
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (current()) onError(files.couldntAttachFile(e))
        return
      }
    // Another pick may have landed while this one was read, so the room is checked here, at the
    // moment the file is added.
    val refusal =
      fileLock.withLock {
        if (!current()) {
          files.discardText(draft.id)
          return
        }
        val full = texts.value.size >= TextFiles.MAX_FILES
        val reason = if (full) FileRefusal.TOO_MANY else roomFor(texts.value, draft.file, draft.tokens, budget)
        if (reason == null) texts.update { it + draft }
        reason
      }
    if (refusal != null) {
      files.discardText(draft.id)
      onError(files.couldntAttachFile(FileRefused(refusal, draft.file.name)))
    }
  }

  /**
   * Saves [text] as the unsent file [id] carries: its name, its size and whether it was cut stay, and
   * the text is what the model reads from now on. It is checked like an attachment, without cutting:
   * non-blank, at most [TextFiles.MAX_TEXT_BYTES], and fitting [budget] with the message's other files
   * and one stored row. A refusal keeps the file as it was. Returns the message for a refusal, or null
   * when the text is saved, or when the draft or the file is gone (there is nothing to say then).
   *
   * Cancelling the caller before the write means nothing is written. The write itself runs to its end,
   * so the file on disk and the file in the draft always agree.
   */
  suspend fun editText(id: String, text: String, budget: Int): String? {
    val owner = generation
    val old = texts.value.firstOrNull { it.id == id } ?: return null
    val early =
      when {
        text.isBlank() -> FileRefusal.EMPTY
        TextFiles.utf8Bytes(text) > TextFiles.MAX_TEXT_BYTES -> FileRefusal.TEXT_TOO_LONG
        else -> null
      }
    if (early != null) return refusedSave(old.file.name, early)
    val edited = TextFile(old.file.name, old.file.sizeBytes, text, old.file.truncated)
    // Without a tokenizer the text is counted in bytes, which no byte-level tokenizer exceeds.
    val tokens = (files.countTokens(text) ?: TextFiles.utf8Bytes(text)) + TextFiles.WRAPPER_TOKENS
    return fileLock.withLock {
      currentCoroutineContext().ensureActive()
      if (owner != generation || texts.value.none { it.id == id }) return null
      roomFor(texts.value.filterNot { it.id == id }, edited, tokens, budget)?.let {
        return refusedSave(old.file.name, it)
      }
      val saved =
        try {
          withContext(NonCancellable) { files.replaceText(id, edited, tokens) }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          return files.couldntSaveFile(old.file.name, e)
        }
      // The draft may have ended while the file was written: the file must not outlive it.
      if (owner != generation || texts.value.none { it.id == id }) {
        files.discardText(id)
        return null
      }
      texts.update { list -> list.map { if (it.id == id) saved else it } }
      null
    }
  }

  private fun refusedSave(name: String, reason: FileRefusal): String =
    files.couldntSaveFile(name, FileRefused(reason, name))

  /**
   * Why [file], costing [tokens], cannot join [others] in a [budget] of tokens, or null when it can.
   * The context is the first limit; the row that stores the files is the second, and it has its own
   * refusal because a message can be too large to store with room left in the context.
   */
  private fun roomFor(others: List<DraftText>, file: TextFile, tokens: Int, budget: Int): FileRefusal? =
    when {
      others.sumOf { it.tokens } + tokens > budget -> FileRefusal.NO_ROOM
      !TextFiles.fitOneMessage(others.map { it.file } + file) -> FileRefusal.MESSAGE_TOO_LARGE
      else -> null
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
