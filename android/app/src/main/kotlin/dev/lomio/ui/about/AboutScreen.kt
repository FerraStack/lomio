package dev.lomio.ui.about

import dev.lomio.ui.components.listScreenInsets
import dev.lomio.ui.components.NavigationBarSpace
import dev.lomio.ui.components.DrawerMenuButton
import dev.lomio.ui.components.readableWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import dev.lomio.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(versionName: String, onOpenDrawer: () -> Unit, modifier: Modifier = Modifier) {
  var licenses by rememberSaveable { mutableStateOf(false) }
  if (licenses) Licenses { licenses = false }
  Scaffold(
    modifier = modifier,
    contentWindowInsets = listScreenInsets,
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.nav_about)) },
        navigationIcon = { DrawerMenuButton(onOpenDrawer) },
      )
    },
  ) { padding ->
    // Scrolls: with large text or in landscape the licence and source lines would be cut off.
    Column(
      Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).readableWidth(720.dp).padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(stringResource(R.string.about_version, versionName), style = MaterialTheme.typography.headlineSmall)
      Text(stringResource(R.string.about_tagline))
      Text(stringResource(R.string.about_licenses), style = MaterialTheme.typography.bodyMedium)
      Text(stringResource(R.string.about_inspiration), style = MaterialTheme.typography.bodyMedium)
      ProjectLink(stringResource(R.string.about_pocketpal), "https://github.com/a-ghorbani/pocketpal-ai")
      TextButton(onClick = { licenses = true }) { Text(stringResource(R.string.about_notices)) }
      ProjectLink(stringResource(R.string.about_source), "https://github.com/FerraStack/lomio")
      NavigationBarSpace()
    }
  }
}

@Composable
private fun ProjectLink(label: String, url: String) {
  val handler = LocalUriHandler.current
  var failed by remember { mutableStateOf(false) }
  TextButton(onClick = { failed = runCatching { handler.openUri(url) }.isFailure }) { Text(label) }
  if (failed) SelectionContainer { Text(url) }
}

@Composable
private fun Licenses(onClose: () -> Unit) {
  val assets = LocalContext.current.assets
  val notices = remember(assets) {
    listOf("Lomio", "PocketPal-AI-MIT", "llama.cpp-MIT", "llama.cpp-dependencies", "KleidiAI-BSD", "Apache-2.0")
      .map { name -> name to assets.open("licenses/$name.txt").bufferedReader().use { it.readText() } }
  }
  AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.about_notices)) },
    text = {
      SelectionContainer {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
          notices.forEach { (name, body) ->
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodySmall)
          }
        }
      }
    },
    confirmButton = { TextButton(onClick = onClose) { Text(stringResource(android.R.string.ok)) } },
  )
}
