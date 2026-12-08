package dev.lomio.data.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import android.content.res.Resources
import dev.lomio.MainActivity
import dev.lomio.R
import dev.lomio.data.ModelFiles
import dev.lomio.data.ModelRepository
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.ModelState
import dev.lomio.data.hf.HfClient
import dev.lomio.data.hf.HubStatusException
import dev.lomio.data.networkMessage
import dev.lomio.data.settings.SettingsRepository
import dev.lomio.engine.localized
import dev.lomio.llama.GgufHeader
import dev.lomio.llama.InvalidModelFileException
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import dev.lomio.ui.components.Format

/**
 * At most [MAX] downloads transfer at once; the rest wait as QUEUED (issue #4). Five parallel
 * multi-GB downloads only make each one slower and keep every one of them exposed to OS limits.
 */
class DownloadGate(permits: Int = MAX) {
  private val semaphore = Semaphore(permits)

  suspend fun <T> run(block: suspend () -> T): T = semaphore.withPermit { block() }

  companion object {
    const val MAX = 2
  }
}

/** What a download attempt needs from the app; [dev.lomio.AppContainer] provides it, tests provide their own. */
interface DownloadDeps {
  val db: LomioDatabase
  val models: ModelRepository
  val hfClient: HfClient
  val settings: SettingsRepository
  val downloader: ResumableDownloader
  val downloadGate: DownloadGate
  val text: Resources
}

/**
 * A file the listing gave no usable size for. Without the true size a download can't tell the file
 * from a stream that never ends, so it isn't started (and isn't retried: asking again changes nothing).
 */
class UnusableSizeException(val path: String) : IOException("No usable size for $path")

/** How a download attempt ended, for the job / worker to report to the OS. */
enum class DownloadOutcome { DONE, RETRY, FAILED }

/**
 * One download attempt, shared by the API 34+ user-initiated job and the WorkManager worker.
 * Progress goes to the DB (the UI observes it) and to [onProgress] for the notification.
 */
class DownloadRunner(private val c: DownloadDeps) {
  suspend fun run(
    modelId: String,
    attempt: Int,
    onProgress: suspend (name: String, done: Long, total: Long) -> Unit,
  ): DownloadOutcome {
    val dao = c.db.models()
    val queued = dao.get(modelId) ?: return DownloadOutcome.FAILED
    if (queued.state != ModelState.DOWNLOADING) dao.updateProgress(modelId, ModelState.QUEUED, queued.bytesDone)
    return c.downloadGate.run { transfer(modelId, attempt, onProgress) }
  }

  private suspend fun transfer(
    modelId: String,
    attempt: Int,
    onProgress: suspend (name: String, done: Long, total: Long) -> Unit,
  ): DownloadOutcome {
    val dao = c.db.models()
    var model = dao.get(modelId) ?: return DownloadOutcome.FAILED
    val repo = model.hfRepo ?: return DownloadOutcome.FAILED
    val path = model.hfFile ?: return DownloadOutcome.FAILED
    val dest = File(model.filePath ?: c.models.hfDestination(repo, path).absolutePath)
    val hf = c.hfClient
    // Read the token ourselves: the process may have been started for this job just now,
    // before the app's async settings collector ran (gated models would 401 otherwise).
    val token = c.settings.current().hfToken

    return try {
      // The weights (one file, or each part of a split model, each resumable on its own), then
      // the vision projector if the repo has one, all from the same commit. A piece whose file
      // is already complete (e.g. a retry after a later part failed) is skipped.
      val projectorDest = model.mmprojFile?.let { File(model.mmprojPath ?: c.models.hfDestination(repo, it).absolutePath) }
      val shards = ModelFiles.decodeShards(model.shards)
      val weights =
        if (shards.size > 1) shards.map { Piece(it.path, File(dest.parentFile, it.path.substringAfterLast('/')), it.size, it.sha256) }
        else listOf(Piece(path, dest, model.sizeBytes, model.sha256))
      val pieces =
        weights + listOfNotNull(model.mmprojFile?.let { Piece(it, projectorDest!!, model.mmprojSize ?: 0, model.mmprojSha256, isProjector = true) })
      // Every piece is announced with its real size, or nothing is started: no request, no .part file.
      pieces.firstOrNull { it.size <= 0 }?.let { throw UnusableSizeException(it.repoPath) }
      // Pin the download to a commit so a resume can never mix two versions of the file. Only now:
      // a row refused above must not touch the network.
      if (model.hfRevision.isNullOrBlank() || model.hfRevision == "main") {
        model = model.copy(hfRevision = hf.commitSha(repo, token = token))
        dao.upsert(model)
      }
      val total = pieces.sumOf { it.size }
      val alreadyDone = pieces.sumOf { it.onDisk() }
      val remaining = (total - alreadyDone).coerceAtLeast(0)
      dest.parentFile?.mkdirs()
      val free = dest.parentFile?.usableSpace ?: Long.MAX_VALUE
      if (remaining + STORAGE_MARGIN_BYTES > free) {
        throw InsufficientStorageException(remaining + STORAGE_MARGIN_BYTES, free)
      }

      dao.updateProgress(modelId, ModelState.DOWNLOADING, alreadyDone, model.errorMessage?.takeIf { it == NO_NOTIFICATION })
      onProgress(model.displayName, alreadyDone, total)

      var lastDbWrite = 0L
      var lastPercent = -1
      var finished = 0L // bytes of the pieces before the current one
      for (piece in pieces) {
        if (piece.complete()) {
          finished += piece.size
          continue
        }
        val url = hf.downloadUrl(repo, piece.repoPath, model.hfRevision!!)
        c.downloader.download(
          url = url,
          dest = piece.dest,
          expectedSize = piece.size,
          expectedSha256 = piece.sha256,
          headers = hf.authHeaders(url, token),
          progressIntervalMs = 500,
        ) { pieceDone, _ ->
          val done = finished + pieceDone
          val now = System.currentTimeMillis()
          if (now - lastDbWrite > 1_000) {
            lastDbWrite = now
            dao.updateProgress(modelId, ModelState.DOWNLOADING, done, dao.get(modelId)?.errorMessage)
          }
          val percent = if (total > 0) (done * 100 / total).toInt() else 0
          if (percent != lastPercent) {
            lastPercent = percent
            onProgress(model.displayName, done, total)
          }
        }
        finished += piece.size
      }
      // Whatever arrived (right size, right hash) must also be a model the loader can read: a file
      // whose header is corrupt, whose tensors are cut short or whose metadata would need too much
      // memory is refused now, with the reason, instead of being marked ready and failing at load.
      for (piece in pieces) {
        // The projector is held to the stricter rules it is loaded with (see PinnedFiles).
        val problem = GgufHeader.inspect(piece.dest, piece.isProjector).problem ?: continue
        piece.dest.delete()
        throw InvalidModelFileException(problem, piece.isProjector)
      }
      val ready =
        c.models.withMetadata(
          model.copy(
            state = ModelState.READY,
            bytesDone = finished,
            filePath = dest.absolutePath,
            mmprojPath = projectorDest?.absolutePath,
            errorMessage = null,
          ),
          dest,
        )
      dao.upsert(ready)
      DownloadOutcome.DONE
    } catch (e: CancellationException) {
      settle(modelId, dest, ModelState.PAUSED, null)
      throw e
    } catch (e: Throwable) {
      val transient =
        e is IOException &&
          e !is ChecksumMismatchException &&
          e !is SizeMismatchException &&
          e !is InsufficientStorageException &&
          e !is UnusableSizeException &&
          e !is InvalidModelFileException &&
          !e.isFinalRefusal()
      if (transient && attempt < MAX_ATTEMPTS) {
        // Network dropped for longer than the downloader's own retries: back off and resume
        // when connectivity returns.
        settle(modelId, dest, ModelState.QUEUED, c.text.getString(R.string.dl_waiting_network, e.networkMessage(c.text) ?: e.message.orEmpty()))
        DownloadOutcome.RETRY
      } else {
        settle(modelId, dest, ModelState.ERROR, userMessage(e))
        DownloadOutcome.FAILED
      }
    }
  }

  /** One file of a model download: the weights or the vision projector. */
  private class Piece(
    val repoPath: String,
    val dest: File,
    val size: Long,
    val sha256: String?,
    val isProjector: Boolean = false,
  )

  private fun Piece.complete() = dest.exists() && (size <= 0 || dest.length() == size)

  /** Bytes of this piece already on disk (finished file or partial download). */
  private fun Piece.onDisk() = if (complete()) dest.length() else c.downloader.partFile(dest).length()

  /** Best-effort state write that never throws (the DB itself may be the problem, e.g. disk full). */
  private suspend fun settle(modelId: String, dest: File, state: ModelState, message: String?) {
    withContext(NonCancellable) {
      runCatching {
        val dao = c.db.models()
        val m = dao.get(modelId)
        // Bytes on disk over all pieces: e.g. finished parts plus the next one's part file.
        val shards = ModelFiles.decodeShards(m?.shards)
        var done =
          if (shards.size > 1) shards.sumOf { Piece("", File(dest.parentFile, it.path.substringAfterLast('/')), it.size, null).onDisk() }
          else Piece("", dest, m?.sizeBytes ?: 0, null).onDisk()
        m?.mmprojPath?.let { done += Piece("", File(it), m.mmprojSize ?: 0, null).onDisk() }
        dao.updateProgress(modelId, state, done, message)
      }
    }
  }

  /** The status a file server or the Hub's API refused a request with; null for any other failure. */
  private val Throwable.httpStatus: Int?
    get() =
      when (this) {
        is HttpStatusException -> code
        is HubStatusException -> code
        else -> null
      }

  /**
   * A 4xx that asking again won't change. The Hub's API also answers 408 (timed out) and 429 (rate
   * limit, which phones behind one carrier address share): those two are asked again later.
   */
  private fun Throwable.isFinalRefusal(): Boolean =
    httpStatus in 400..499 && !(this is HubStatusException && (code == 408 || code == 429))

  private fun userMessage(e: Throwable): String =
    when {
      e.httpStatus == 401 || e.httpStatus == 403 -> c.text.getString(R.string.dl_access_denied, e.httpStatus)
      e.httpStatus == 404 -> c.text.getString(R.string.dl_not_found)
      e is InsufficientStorageException -> c.text.getString(R.string.err_no_space, Format.bytes(e.needed), Format.bytes(e.free))
      e is ChecksumMismatchException -> c.text.getString(R.string.dl_corrupt)
      e is UnusableSizeException -> c.text.getString(R.string.dl_size_unknown, e.path.substringAfterLast('/'))
      // A server that sends too much is cut off at the first extra bytes, so how much it had is unknown.
      e is SizeMismatchException && e.actual > e.expected -> c.text.getString(R.string.dl_size_over, Format.bytes(e.expected))
      // The shortfall, not the size received: two close sizes would round to the same text.
      e is SizeMismatchException -> c.text.getString(R.string.dl_size_short, Format.bytes(e.expected - e.actual), Format.bytes(e.expected))
      e is InvalidModelFileException -> e.problem.localized(c.text, e.projector)
      else -> e.networkMessage(c.text) ?: e.message ?: e.javaClass.simpleName
    }

  companion object {
    const val MAX_ATTEMPTS = 8
    /** Keep this much free space beyond the file itself. */
    const val STORAGE_MARGIN_BYTES = 300L * 1024 * 1024
    /**
     * Stored on the card when Android refused the foreground notification (API 31–33). A
     * marker compared by value; the UI shows R.string.dl_no_notification instead.
     */
    const val NO_NOTIFICATION =
      "Running without a notification, so Android may pause it while Lomio is in the background."
  }
}

/** The ongoing download notification, shared by the job and the worker. */
object DownloadNotifications {
  private const val CHANNEL = "downloads"

  fun build(context: Context, name: String?, done: Long, total: Long, pause: PendingIntent?): Notification {
    val nm = context.getSystemService(NotificationManager::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.dl_channel), NotificationManager.IMPORTANCE_LOW))
    }
    val percent = if (total > 0) (done * 100 / total).toInt() else 0
    val open =
      PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
      )
    return NotificationCompat.Builder(context, CHANNEL)
      .setSmallIcon(R.drawable.ic_stat_download)
      .setContentTitle(if (name != null) context.getString(R.string.dl_notification_title, name) else context.getString(R.string.dl_waiting_title))
      .setContentText(if (name == null) context.getString(R.string.dl_waiting_text) else if (total > 0) "$percent%" else context.getString(R.string.dl_starting))
      .setProgress(100, percent, name == null || total <= 0)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setContentIntent(open)
      .apply { if (pause != null) addAction(0, context.getString(R.string.action_pause), pause) }
      .build()
  }
}
