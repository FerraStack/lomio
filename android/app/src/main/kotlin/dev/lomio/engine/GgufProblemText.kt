package dev.lomio.engine

import android.content.res.Resources
import dev.lomio.R
import dev.lomio.llama.GgufProblem

/** [GgufProblem] in the app's language; the llama module has no resources of its own. */
fun GgufProblem.localized(resources: Resources): String =
  resources.getString(
    when (this) {
      GgufProblem.UNREADABLE -> R.string.gguf_unreadable
      GgufProblem.TOO_SMALL -> R.string.gguf_too_small
      GgufProblem.BAD_MAGIC -> R.string.gguf_bad_magic
      GgufProblem.BAD_VERSION -> R.string.gguf_bad_version
      GgufProblem.TRUNCATED -> R.string.gguf_truncated
      GgufProblem.BAD_COUNT -> R.string.gguf_bad_count
      GgufProblem.BAD_LENGTH -> R.string.gguf_bad_length
      GgufProblem.BAD_TYPE -> R.string.gguf_bad_type
      GgufProblem.WRONG_VALUE_TYPE -> R.string.gguf_wrong_value_type
      GgufProblem.BAD_ALIGNMENT -> R.string.gguf_bad_alignment
      GgufProblem.BAD_TENSOR -> R.string.gguf_bad_tensor
      GgufProblem.METADATA_TOO_LARGE -> R.string.gguf_metadata_too_large
      GgufProblem.BAD_SPLIT -> R.string.gguf_bad_split
      GgufProblem.CHANGED -> R.string.gguf_changed
    }
  )
