package dev.lomio.ui.chat

import dev.lomio.data.ChatRepository

/**
 * Writes that a dialog of one chat sends back (Rename, System prompt, message Delete).
 *
 * The dialog tells which chat it was opened in. A launcher shortcut or the drawer can make another
 * chat the open one before the dialog is recomposed away, so a write whose chat is no longer open
 * is dropped instead of landing on the chat the user switched to, or on a chat they left.
 */
internal class ChatEdits(private val chats: ChatRepository, private val openChatId: () -> String?) {
  suspend fun rename(chatId: String, title: String) {
    if (openChatId() == chatId) chats.rename(chatId, title)
  }

  suspend fun setSystemPrompt(chatId: String, prompt: String) {
    if (openChatId() == chatId) chats.setSystemPrompt(chatId, prompt)
  }

  suspend fun deleteMessage(chatId: String, messageId: String) {
    if (openChatId() == chatId) chats.deleteMessage(chatId, messageId)
  }
}
