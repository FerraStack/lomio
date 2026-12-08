package dev.lomio.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.lomio.R
import dev.lomio.domain.LoadSettings
import dev.lomio.llama.CacheLimit
import dev.lomio.llama.CacheRules
import dev.lomio.llama.FlashAttention
import dev.lomio.llama.KvCacheType

/** Test tags of the segments, e.g. "flash-off" and "kv-q8_0". */
fun flashTag(value: FlashAttention) = "flash-${value.id}"

fun kvTag(value: KvCacheType) = "kv-${value.id}"

/**
 * Flash attention and the context cache type, for one settings layer. What a load would not use is
 * disabled and says why ([CacheRules]); the selected segment is what a load with these settings
 * uses.
 *
 * @param base what this layer inherits (empty for the global layer).
 * @param own this layer's own values.
 * @param inheritedFrom null for the global layer, which has nothing to fall back to.
 * @param modelAllowsQuantized false when this model can't have a q8_0 cache.
 */
@Composable
fun ContextCacheControls(
  base: LoadSettings,
  own: LoadSettings,
  inheritedFrom: InheritedFrom?,
  gpuOn: Boolean,
  modelAllowsQuantized: Boolean,
  onChange: (LoadSettings) -> Unit,
) {
  val choice =
    CacheRules.resolve(
      FlashAttention.fromId(own.flashAttention ?: base.flashAttention),
      KvCacheType.fromId(own.kvCacheType ?: base.kvCacheType),
      gpu = gpuOn,
      modelAllowsQuantized = modelAllowsQuantized,
    )
  val quantized = choice.kvCacheType != KvCacheType.F16
  ChoiceRow(
    label = stringResource(R.string.load_flash_attn),
    description = stringResource(R.string.load_flash_attn_sub),
    options = FlashAttention.entries,
    selected = choice.flashAttention,
    text = {
      stringResource(
        when (it) {
          FlashAttention.AUTO -> R.string.load_flash_auto
          FlashAttention.ON -> R.string.load_flash_on
          FlashAttention.OFF -> R.string.load_flash_off
        }
      )
    },
    tag = ::flashTag,
    enabled = { !gpuOn && !(it == FlashAttention.OFF && quantized) },
    reason = if (quantized) stringResource(R.string.load_flash_off_blocked) else null,
    overridden = own.flashAttention != null,
    inheritedFrom = inheritedFrom,
    onReset = { onChange(own.copy(flashAttention = null)) },
    onSelect = { onChange(own.copy(flashAttention = it.id)) },
  )
  val flashOff = choice.flashAttention == FlashAttention.OFF
  ChoiceRow(
    label = stringResource(R.string.load_kv_type),
    description =
      stringResource(R.string.load_kv_type_sub) +
        if (inheritedFrom == null) " " + stringResource(R.string.load_kv_global_note) else "",
    options = KvCacheType.entries,
    selected = choice.kvCacheType,
    text = { it.id },
    tag = ::kvTag,
    enabled = { !gpuOn && (it == KvCacheType.F16 || (!flashOff && modelAllowsQuantized)) },
    reason =
      when {
        choice.limit == CacheLimit.GPU -> null // said once, below both rows
        flashOff -> stringResource(R.string.load_kv_needs_flash)
        !modelAllowsQuantized -> stringResource(R.string.load_kv_model_unsupported)
        else -> null
      },
    overridden = own.kvCacheType != null,
    inheritedFrom = inheritedFrom,
    onReset = { onChange(own.copy(kvCacheType = null)) },
    onSelect = { onChange(own.copy(kvCacheType = it.id)) },
  )
  if (gpuOn) {
    Text(
      stringResource(R.string.load_cache_gpu_note),
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.padding(vertical = 4.dp),
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ChoiceRow(
  label: String,
  description: String,
  options: List<T>,
  selected: T,
  text: @Composable (T) -> String,
  tag: (T) -> String,
  enabled: (T) -> Boolean,
  reason: String?,
  overridden: Boolean,
  inheritedFrom: InheritedFrom?,
  onReset: () -> Unit,
  onSelect: (T) -> Unit,
) {
  Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
    if (inheritedFrom == null) {
      Text(label, style = MaterialTheme.typography.bodyLarge)
    } else {
      OverrideHeader(label, "", overridden, inheritedFrom, onReset)
    }
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
      options.forEachIndexed { i, option ->
        SegmentedButton(
          selected = option == selected,
          onClick = { onSelect(option) },
          shape = SegmentedButtonDefaults.itemShape(i, options.size),
          enabled = enabled(option),
          modifier = Modifier.testTag(tag(option)),
        ) {
          Text(text(option), maxLines = 1)
        }
      }
    }
    Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    reason?.let {
      Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 2.dp))
    }
  }
}
