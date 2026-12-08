package dev.lomio.ui.bench

import dev.lomio.ui.components.listScreenInsets
import dev.lomio.ui.components.NavigationBarSpace
import dev.lomio.ui.components.DrawerMenuButton
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.lomio.llama.BenchResult
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.testTag
import dev.lomio.R
import androidx.annotation.StringRes

enum class BenchProfile(@StringRes val label: Int, val pp: Int, val tg: Int, val reps: Int) {
  FAST(R.string.bench_fast, 128, 32, 1),
  DEFAULT(R.string.bench_default, 512, 128, 3),
}

data class BenchUiState(
  val modelName: String? = null,
  val profile: BenchProfile = BenchProfile.FAST,
  val running: Boolean = false,
  val result: BenchResult? = null,
  val error: String? = null,
  val systemInfo: String? = null,
  /** Where the loaded model runs (ModelInfo.backend), e.g. "CPU". */
  val backend: String? = null,
  /** Why the model is on the CPU although GPU acceleration is on. */
  val gpuNote: String? = null,
)

/** Lets tests measure the screen's readable-width column. */
const val BENCH_CONTENT_TAG = "bench-content"

/** Local llama-bench style benchmark (RESEARCH.md §9.4); no leaderboard. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BenchmarkScreen(
  state: BenchUiState,
  onOpenDrawer: () -> Unit,
  onProfile: (BenchProfile) -> Unit,
  onRun: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Scaffold(
    modifier = modifier,
    contentWindowInsets = listScreenInsets,
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.bench_title)) },
        navigationIcon = { DrawerMenuButton(onOpenDrawer) },
      )
    },
  ) { padding ->
    // The outer column is the scrolling window; the tagged inner column is the readable text column,
    // so the tag measures the capped width and not the window.
    Column(
      Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Column(
        Modifier.widthIn(max = 720.dp).fillMaxWidth().testTag(BENCH_CONTENT_TAG).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Text(
          state.modelName?.let { stringResource(R.string.bench_model, it) } ?: stringResource(R.string.bench_no_model),
          style = MaterialTheme.typography.bodyLarge,
        )
        state.backend?.let { Text(stringResource(R.string.bench_runs_on, it), style = MaterialTheme.typography.bodyMedium) }
        state.gpuNote?.let {
          Text(stringResource(R.string.bench_gpu_not_used, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          BenchProfile.entries.forEach { p ->
            FilterChip(selected = p == state.profile, onClick = { onProfile(p) }, label = { Text(stringResource(p.label)) })
          }
        }
        Button(onClick = onRun, enabled = state.modelName != null && !state.running) { Text(stringResource(R.string.bench_run)) }
        if (state.running) {
          LinearProgressIndicator(Modifier.fillMaxWidth())
          Text(stringResource(R.string.bench_keep_open), style = MaterialTheme.typography.bodySmall)
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.result?.let { r ->
          ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text(r.modelDescription, style = MaterialTheme.typography.titleSmall)
              Text(stringResource(R.string.bench_pp, r.pp, r.ppTokensPerSec, r.ppStdDev))
              Text(stringResource(R.string.bench_tg, r.tg, r.tgTokensPerSec, r.tgStdDev))
              Text(pluralStringResource(R.plurals.bench_backend_runs, r.repetitions, r.backend, r.repetitions), style = MaterialTheme.typography.bodySmall)
            }
          }
        }
        state.systemInfo?.let {
          Text(stringResource(R.string.bench_system_info), style = MaterialTheme.typography.titleSmall)
          Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
      NavigationBarSpace()
    }
  }
}

