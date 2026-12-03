package dev.lomio.ui.models

import android.content.Context
import dev.lomio.data.download.DownloadScheduler
import dev.lomio.llama.GgufMetadata

/** Records what a download queues; unit tests never start WorkManager or a user-initiated job. */
class RecordingScheduler(context: Context) : DownloadScheduler(context) {
  val queued = mutableListOf<Pair<String, Long>>()

  override fun enqueue(modelId: String, estimatedBytes: Long): DownloadScheduler.Path {
    queued += modelId to estimatedBytes
    return DownloadScheduler.Path.WORK_MANAGER
  }

  override fun cancel(modelId: String) = Unit
}

/** A GGUF header that says only what a test needs: the llama.cpp `general.file_type`. */
fun ggufHeader(fileType: Int?) =
  GgufMetadata(
    architecture = null, name = null, sizeLabel = null, fileType = fileType, nCtxTrain = null, nLayer = null,
    nEmbd = null, nHead = null, nHeadKv = null, keyLength = null, valueLength = null, chatTemplate = null,
    nTensors = 0, nParams = 0,
  )
