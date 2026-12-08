package dev.lomio.data.transfer

import androidx.room.withTransaction
import dev.lomio.data.Attachments
import dev.lomio.data.StatsCodec
import dev.lomio.data.db.ConversationEntity
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.MessageEntity
import dev.lomio.data.db.MessageRole
import dev.lomio.data.db.MessageStatus
import dev.lomio.domain.JsonDepth
import dev.lomio.domain.MessageTree
import dev.lomio.domain.TextFile
import dev.lomio.domain.TextFiles
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The JSON export format. Versioned so a future app can still read it; everything a chat needs
 * to come back identical (all message versions, the shown branch, per-chat settings) is in it.
 */
@Serializable
data class ArchiveFile(
  val format: String = FORMAT,
  /**
   * 1, or [VERSION_WITH_FILES] when some message carries files. A build that knows nothing of files
   * would import such an export and drop them without a word; the higher number makes it refuse.
   */
  val version: Int = 1,
  val exportedAt: Long,
  val app: String = "Lomio",
  val conversations: List<ArchiveConversation>,
) {
  companion object {
    const val FORMAT = "lomio-chats"
    /** The newest version this build reads. */
    const val VERSION_WITH_FILES = 2
  }
}

@Serializable
data class ArchiveConversation(
  val id: String,
  val title: String,
  val pinned: Boolean = false,
  val createdAt: Long,
  val updatedAt: Long,
  val systemPrompt: String? = null,
  /** Per-chat sampler overrides, as stored (GenerationSettings JSON). */
  val generationJson: String? = null,
  val leafId: String? = null,
  val messages: List<ArchiveMessage>,
)

@Serializable
data class ArchiveMessage(
  val id: String,
  val parentId: String? = null,
  val role: String,
  val content: String,
  val reasoning: String? = null,
  val status: String = "COMPLETE",
  val model: String? = null,
  @SerialName("stats") val statsJson: String? = null,
  val createdAt: Long,
  /** Attached text files, contents included; null for none. */
  val files: List<TextFile>? = null,
)

data class ImportResult(val imported: Int, val skipped: Int)

open class ArchiveException(message: String) : Exception(message)

/** An export refused because a message (or the chat's own settings) in [chatTitle] is over what an import accepts. */
class ArchiveRowTooLargeException(val chatTitle: String) :
  ArchiveException("A message in \"$chatTitle\" is too long to back up.")

/** Export and import of chats (RESEARCH.md §9.3 "Data"). */
class ChatArchive(
  private val db: LomioDatabase,
  private val clock: () -> Long = System::currentTimeMillis,
  /** Largest backup written or read; one number for both, so what is exported can be restored. */
  private val maxFileBytes: Long = MAX_IMPORT_BYTES,
) {
  companion object {
    /** User-facing errors; the UI shows them translated (see TransferViewModel). */
    const val NOT_LOMIO = "This isn't a Lomio chat export."
    const val NEWER_VERSION = "This export is from a newer Lomio; update the app first."
    const val TOO_LARGE = "This file is too large to be a Lomio chat export."
    const val EXPORT_TOO_LARGE = "These chats are too large for one backup file."

    /** Largest export read into memory (64 MB is years of chat; the app's own exports are a few MB). */
    const val MAX_IMPORT_BYTES = 64L * 1024 * 1024

    /**
     * Most bytes of text one database row may hold. Android reads a row through a 2 MiB cursor
     * window, and a row that doesn't fit throws when read: the chat would never open again. The whole
     * row counts (ids, parent, text, reasoning, stats), not one field, so an id of 2 MiB over a one-word
     * message is as unreadable as a 2 MiB message. The limit sits under the window and above what
     * Lomio itself writes: a prompt of any length a chat can usefully send (a 200,001-character one
     * is 600 KB at most) is exported and imports again.
     */
    const val MAX_ROW_BYTES = 1_572_864

    /** Longest id (the app's own are 36-character UUIDs). */
    const val MAX_ID_CHARS = 256

    /** What each column costs beside its text in a cursor window (type tag, offset, terminator). */
    private const val COLUMN_OVERHEAD = 16

    /** Bytes [s] takes in UTF-8, counted without encoding it (a lone surrogate counts as 3, the worst case). */
    internal fun utf8Size(s: String?): Long {
      if (s == null) return 0
      var n = 0L
      var i = 0
      while (i < s.length) {
        val c = s[i]
        when {
          c.code < 0x80 -> n += 1
          c.code < 0x800 -> n += 2
          Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> {
            n += 4
            i++
          }
          else -> n += 3
        }
        i++
      }
      return n
    }

    /** Bytes the columns [texts] take in a cursor window. */
    private fun rowBytes(vararg texts: String?): Long = texts.sumOf { utf8Size(it) + COLUMN_OVERHEAD }

    /**
     * What a message's files add to its row, as they are stored. Nothing when it has none, so a backup
     * from before files existed fits exactly as it did.
     */
    private fun filesBytes(files: List<TextFile>?): Long =
      TextFiles.encode(files.orEmpty())?.let { rowBytes(it) } ?: 0

    /**
     * Whether every row [c] would be stored as (ids and links included) can be read back. Import and
     * export both ask this, so an export never holds a chat that an import would refuse.
     */
    private fun rowsFit(c: ArchiveConversation): Boolean {
      if (rowBytes(c.id, c.title, c.systemPrompt, c.generationJson, c.leafId) > MAX_ROW_BYTES) return false
      if (listOfNotNull(c.id, c.leafId).any { it.length > MAX_ID_CHARS }) return false
      return c.messages.all { m ->
        listOfNotNull(m.id, m.parentId).none { it.length > MAX_ID_CHARS } &&
          rowBytes(m.id, c.id, m.parentId, m.role, m.content, m.reasoning, m.status, m.model, m.statsJson) +
            filesBytes(m.files) <= MAX_ROW_BYTES
      }
    }

    /** The text of [c], in bytes: a lower bound of what it adds to a backup file. */
    private fun textBytes(c: ArchiveConversation): Long =
      utf8Size(c.title) + utf8Size(c.systemPrompt) + utf8Size(c.generationJson) +
        c.messages.sumOf { m ->
          utf8Size(m.content) + utf8Size(m.reasoning) + utf8Size(m.statsJson) +
            m.files.orEmpty().sumOf { utf8Size(it.name) + utf8Size(it.text) }
        }

    /**
     * Reads an export from [input], refusing more than [max] bytes. The size is checked as the bytes
     * arrive, so a file that lies about its length (or a stream with none) is cut off, not buffered.
     */
    fun readLimited(input: InputStream, max: Long = MAX_IMPORT_BYTES): String {
      val out = ByteArrayOutputStream()
      val buf = ByteArray(64 * 1024)
      var total = 0L
      while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
        if (total > max) throw ArchiveException(TOO_LARGE)
        out.write(buf, 0, n)
      }
      return out.toString(Charsets.UTF_8)
    }
  }

  private val json = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
  }

  private suspend fun conversations(ids: Collection<String>?): List<ConversationEntity> {
    val all = db.conversations().all()
    return if (ids == null) all else all.filter { it.id in ids }
  }

  /**
   * The chats [ids] (all if null) as a backup file. Refuses, before the caller writes anything, a
   * backup [importJson] would refuse: [ArchiveRowTooLargeException] for a message over the row limit,
   * [ArchiveException] with [EXPORT_TOO_LARGE] for a file over the size limit.
   */
  suspend fun exportJson(ids: Collection<String>? = null): String {
    // Counted while collecting, so a history far over the limit is refused without being encoded.
    var text = 0L
    val convs = conversations(ids).map { c ->
      val msgs = db.messages().list(c.id)
      ArchiveConversation(
        id = c.id,
        title = c.title,
        pinned = c.pinned,
        createdAt = c.createdAt,
        updatedAt = c.updatedAt,
        systemPrompt = c.systemPrompt,
        generationJson = c.genOverrideJson,
        leafId = c.leafId,
        messages =
          msgs.map {
            ArchiveMessage(
              it.id, it.parentId, it.role.wire, it.content, it.reasoning, it.status.name, it.modelId, it.statsJson, it.createdAt,
              files = TextFiles.decodeStored(it.files).takeIf { f -> f.isNotEmpty() },
            )
          },
      ).also { chat ->
        if (!rowsFit(chat)) throw ArchiveRowTooLargeException(chat.title)
        text += textBytes(chat)
        if (text > maxFileBytes) throw ArchiveException(EXPORT_TOO_LARGE)
      }
    }
    val version = if (convs.any { c -> c.messages.any { it.files != null } }) ArchiveFile.VERSION_WITH_FILES else 1
    val file =
      json.encodeToString(ArchiveFile.serializer(), ArchiveFile(version = version, exportedAt = clock(), conversations = convs))
    // Escapes, ids and layout come on top of the text: the finished file is what must fit.
    if (utf8Size(file) > maxFileBytes) throw ArchiveException(EXPORT_TOO_LARGE)
    return file
  }

  /** Readable Markdown of the shown branch of each chat. Not importable (use JSON for that). */
  suspend fun exportMarkdown(ids: Collection<String>? = null, zone: ZoneId = ZoneId.systemDefault()): String {
    val date = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.US).withZone(zone)
    val models = db.models().all().associate { it.id to it.displayName }
    return buildString {
      conversations(ids).forEachIndexed { i, c ->
        if (i > 0) append("\n---\n\n")
        append("# ").append(c.title.trim()).append("\n\n")
        append("_Exported from Lomio · ").append(date.format(Instant.ofEpochMilli(clock()))).append("_\n\n")
        c.systemPrompt?.takeIf { it.isNotBlank() }?.let { append("> **System:** ").append(it.trim().replace("\n", "\n> ")).append("\n\n") }
        MessageTree.path(db.messages().list(c.id), c.leafId).forEach { m ->
          when (m.role) {
            MessageRole.USER -> append("**You**\n\n")
            MessageRole.ASSISTANT -> {
              append("**Assistant**")
              m.modelId?.let(models::get)?.let { append(" · ").append(it) }
              append("\n\n")
            }
            MessageRole.SYSTEM -> append("**System**\n\n")
          }
          append(m.content.trim()).append("\n\n")
          // Text files are part of the chat, so their contents are in the export.
          TextFiles.decodeStored(m.files).forEach { f ->
            append("**Attached file:** ").append(f.name)
            if (f.truncated) append(" _(only the beginning)_")
            append("\n\n")
            with(TextFiles) { appendFenced(f.text) }
            append("\n\n")
          }
          // Images stay on the device; the export is text only.
          Attachments.decode(m.attachments).size.takeIf { it > 0 }?.let { n ->
            append("_(").append(if (n == 1) "1 image" else "$n images").append(" not included)_\n\n")
          }
        }
      }
    }.trimEnd() + "\n"
  }

  /**
   * Imports a JSON export. Chats whose id already exists are skipped, so importing the same
   * file twice is harmless. Model links are dropped when that model isn't on this device.
   */
  suspend fun importJson(text: String): ImportResult {
    // Deep nesting is refused before parsing: it can only be an attack or a different file.
    if (text.length > maxFileBytes) throw ArchiveException(TOO_LARGE)
    if (JsonDepth.exceeds(text)) throw ArchiveException(NOT_LOMIO)
    val file =
      runCatching { json.decodeFromString(ArchiveFile.serializer(), text) }
        .getOrElse { throw ArchiveException(NOT_LOMIO) }
    if (file.format != ArchiveFile.FORMAT) throw ArchiveException(NOT_LOMIO)
    if (file.version > ArchiveFile.VERSION_WITH_FILES) throw ArchiveException(NEWER_VERSION)
    if (file.version < 1) throw ArchiveException(NOT_LOMIO)
    // Every row that would be written is measured first, as it would be stored (ids and links
    // included): one that couldn't be read back refuses the whole file before anything is written.
    if (!file.conversations.all { rowsFit(it) }) throw ArchiveException(TOO_LARGE)
    // Lomio never writes more files into a message than it lets a user attach.
    if (file.conversations.any { c -> c.messages.any { (it.files?.size ?: 0) > TextFiles.MAX_FILES } }) {
      throw ArchiveException(NOT_LOMIO)
    }
    var imported = 0
    var skipped = 0
    db.withTransaction {
      val models = db.models().all().map { it.id }.toSet()
      for (c in file.conversations) {
        if (db.conversations().get(c.id) != null) {
          skipped++
          continue
        }
        db.conversations().insert(
          ConversationEntity(
            id = c.id,
            title = c.title.ifBlank { "Imported chat" },
            modelId = null,
            systemPrompt = c.systemPrompt,
            genOverrideJson = c.generationJson,
            pinned = c.pinned,
            createdAt = c.createdAt,
            updatedAt = c.updatedAt,
            leafId = c.leafId,
          )
        )
        c.messages.forEach { m ->
          // A message id is the primary key: one that already exists (in another chat, or earlier in
          // this file) is skipped, so a crafted export can't move or overwrite someone else's message.
          if (db.messages().get(m.id) != null) return@forEach
          db.messages().upsert(
            MessageEntity(
              id = m.id,
              conversationId = c.id,
              parentId = m.parentId,
              role = MessageRole.entries.firstOrNull { it.wire == m.role } ?: MessageRole.USER,
              content = m.content,
              reasoning = m.reasoning,
              status =
                runCatching { MessageStatus.valueOf(m.status) }.getOrDefault(MessageStatus.COMPLETE)
                  .let { if (it == MessageStatus.STREAMING) MessageStatus.STOPPED else it },
              modelId = m.model?.takeIf { it in models },
              statsJson = m.statsJson?.takeIf { StatsCodec.decode(it) != null },
              createdAt = m.createdAt,
              // Names from the file are shown and put in prompts: cleaned like a picked file's.
              files =
                TextFiles.encode(
                  m.files.orEmpty().map { it.copy(name = TextFiles.cleanName(it.name), sizeBytes = it.sizeBytes.coerceAtLeast(0)) }
                ),
            )
          )
        }
        imported++
      }
    }
    return ImportResult(imported, skipped)
  }
}
