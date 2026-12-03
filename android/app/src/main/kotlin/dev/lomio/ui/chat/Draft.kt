package dev.lomio.ui.chat

import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** What [Draft] needs from the outside: reading and storing images, and the words for what went wrong. */
internal interface DraftFiles {
  /** Copies the image at [uri] into app storage and returns the stored file's name; throws when it can't. */
  suspend fun import(uri: Uri): String

  /** The type the provider declares for [uri], or null. */
  suspend fun typeOf(uri: Uri): String?

  /** Removes an imported file nobody refers to. */
  fun discard(name: String)

  fun notAnImage(): String

  fun couldntAttach(cause: Exception): String
}

/**
 * The unsent extras of the open chat: the text another app shared ([shared]) and the images waiting
 * for the next message ([images]). It is the one owner of both, kept in the view model and saved
 * with it, so a rotation, a visit to another screen or process death changes nothing.
 *
 * A draft belongs to the chat it was made for. [clear] (opening any chat, sending, a second share)
 * ends it, and an image import that was started for it and finishes afterwards is thrown away
 * instead of landing in whatever draft or chat is open by then.
 */
internal class Draft(restored: Bundle?, private val files: DraftFiles, private val onError: (String) -> Unit) {
  val shared = MutableStateFlow(SharedDraft.restore(restored?.getBundle(SHARED)))
  val images = MutableStateFlow(restored?.getStringArrayList(IMAGES).orEmpty().take(MAX_IMAGES))

  /** Bumped by every [clear]; work started under one value must not touch the draft of another. */
  private var generation = 0

  /** Ends the current draft and its images; what an import started earlier brings is dropped. */
  fun clear() {
    generation++
    shared.value = null
    images.value = emptyList()
  }

  /**
   * A new draft of its own: the previous one, if any, is replaced in one step (never an empty draft
   * in between), and what an import started for it brings is dropped.
   */
  fun startShared(draft: SharedDraft) {
    generation++
    images.value = emptyList()
    shared.value = draft
  }

  fun remove(name: String) = images.update { it - name }

  /**
   * Imports [uris] as images for the next message. With [checkType] (content another app handed
   * over) only what the provider declares as an image is copied. Each step that waits re-checks
   * that the draft it started for is still the current one.
   */
  suspend fun attach(uris: List<Uri>, checkType: Boolean = false) {
    val owner = generation
    for (uri in uris) {
      if (images.value.size >= MAX_IMAGES) return
      if (checkType) {
        val type = try { files.typeOf(uri) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        if (owner != generation) return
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
        return
      }
      images.update { it + name }
    }
  }

  fun save(): Bundle =
    Bundle().apply {
      shared.value?.let { putBundle(SHARED, it.save()) }
      putStringArrayList(IMAGES, ArrayList(images.value))
    }

  companion object {
    const val MAX_IMAGES = 4
    private const val SHARED = "shared"
    private const val IMAGES = "images"
  }
}
