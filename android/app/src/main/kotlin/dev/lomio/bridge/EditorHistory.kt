package dev.lomio.bridge

import androidx.room.withTransaction
import dev.ferrastack.local.LocalChat
import dev.lomio.data.ChatRepository
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.MessageRole
import dev.lomio.data.db.MessageStatus

internal class BridgeProblem(val reason: String) : Exception(reason)

/**
 * The service supplies the one association kept by Lomio. There is no query by arbitrary client ID.
 * A save appends to the current branch only if the previous turns are still identical.
 */
internal class EditorHistory(private val db: LomioDatabase, private val chats: ChatRepository) {
  suspend fun read(link: String): List<String> = db.withTransaction {
    if (chats.conversation(link) == null) throw BridgeProblem("missing")
    val path = chats.messages(link)
    if (path.any { it.status == MessageStatus.STREAMING }) throw BridgeProblem("busy")
    if (path.withIndex().any { (index, row) ->
        row.role != role(index) || row.status != MessageStatus.COMPLETE ||
          !row.files.isNullOrBlank() || !row.attachments.isNullOrBlank()
      }) throw BridgeProblem("text_only")
    val turns = path.map { it.content }
    if (!LocalChat.valid(turns, completed = true)) throw BridgeProblem("history")
    turns
  }

  suspend fun save(
    linked: String?,
    requested: String?,
    expected: Int,
    turns: List<String>,
    model: String?,
  ): String = db.withTransaction {
    if (!LocalChat.valid(turns, completed = true)) throw BridgeProblem("history")
    val id = if (requested == null) {
      if (expected != 0) throw BridgeProblem("conflict")
      val title = turns.first().lineSequence().first().take(60)
      chats.create(model, "Ferride · $title").id
    } else {
      if (requested != linked) throw BridgeProblem("missing")
      val remote = read(requested)
      // A retry after the reply got lost must not duplicate the last message.
      if (remote == turns) return@withTransaction requested
      if (expected != remote.size || expected >= turns.size || turns.take(expected) != remote) {
        throw BridgeProblem("conflict")
      }
      requested
    }
    for (i in expected until turns.size) {
      chats.addMessage(id, role(i), turns[i], modelId = if (i % 2 == 1) model else null)
    }
    id
  }

  private fun role(index: Int) = if (index % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT
}
