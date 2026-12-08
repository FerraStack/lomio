package dev.lomio.llama

/**
 * The native calls [LlamaEngine] makes to load, describe and free a model: the seam that lets the
 * engine's own logic (what is checked before a load, what is released after a failed one) be tested
 * on the JVM with a fake, while the app uses [Real].
 */
interface NativeModelApi {
  fun ensureInitialized(nativeLibDir: String)

  /** Loads a model (and its projector) and returns its handle; throws when llama.cpp refuses. */
  fun load(path: String, params: LoadParams): Long

  /** See [NativeBridge.nativeModelInfo]. */
  fun modelInfo(handle: Long, longs: LongArray, strings: Array<ByteArray?>)

  fun free(handle: Long)

  /** The JNI library. */
  object Real : NativeModelApi {
    override fun ensureInitialized(nativeLibDir: String) = NativeBridge.ensureInitialized(nativeLibDir)

    override fun load(path: String, params: LoadParams): Long =
      NativeBridge.nativeLoad(
        path.toByteArray(),
        params.nCtx,
        params.nThreads,
        params.nBatch,
        params.nGpuLayers,
        params.useMmap,
        params.chatTemplate?.takeIf { it.isNotBlank() }?.toByteArray(),
        params.mmprojPath?.toByteArray(),
        params.flashAttention.ordinal,
        params.kvCacheType.ordinal,
      )

    override fun modelInfo(handle: Long, longs: LongArray, strings: Array<ByteArray?>) =
      NativeBridge.nativeModelInfo(handle, longs, strings)

    override fun free(handle: Long) = NativeBridge.nativeFree(handle)
  }
}
