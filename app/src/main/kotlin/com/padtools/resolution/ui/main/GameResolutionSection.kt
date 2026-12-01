package com.padtools.resolution.ui.main

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.padtools.resolution.display.ShizukuState
import com.padtools.resolution.games.Downscale
import kotlin.math.roundToInt

/**
 * Per-game render resolution: the game draws at fewer pixels while the screen, the home screen
 * and other apps stay at full resolution. Applied through Shizuku, or from a computer.
 */
@Composable
internal fun GameResolutionSection(viewModel: GameResolutionViewModel = viewModel()) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val secondary = MaterialTheme.colorScheme.onSurfaceVariant

  LifecycleResumeEffect(Unit) {
    viewModel.refresh()
    onPauseOrDispose {}
  }

  Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text("Game resolution", style = MaterialTheme.typography.titleMedium)
      Text(
        "Lowers the resolution a game draws at without changing the screen, like a resolution " +
          "setting on a PC. The home screen and other apps stay sharp, and the game is not " +
          "restarted when you switch away. Open the game from its own icon.",
        style = MaterialTheme.typography.bodyMedium,
        color = secondary,
      )
    }

    ShizukuStatus(
      state = state.shizuku,
      onAllow = viewModel::requestShizukuAccess,
      onOpenShizuku = {
        try {
          viewModel.openShizukuIntent()?.let(context::startActivity)
        } catch (e: ActivityNotFoundException) {
          // Uninstalled a moment ago; the next refresh says so.
        }
      },
    )

    state.rows.forEach { row -> GameResolutionCard(row, state, viewModel) }

    OutlinedButton(onClick = viewModel::openPicker, enabled = !state.busy) { Text("Add a game") }

    Text(
      "Only apps that declare themselves as games can be lowered this way. A game that is open " +
        "when you change it switches the next time it starts.",
      style = MaterialTheme.typography.bodyMedium,
      color = secondary,
    )

    if (state.computerCommands.isNotEmpty() || state.rows.isNotEmpty()) {
      ComputerCommands(state, onToggle = viewModel::toggleComputerCommands)
    }
  }

  state.picker?.let { games ->
    GamePicker(
      apps = games,
      onPick = viewModel::add,
      onClose = viewModel::closePicker,
      emptyText = "No more games found. Only apps that declare themselves as games can be lowered.",
    )
  }

  state.error?.let { message ->
    AlertDialog(
      onDismissRequest = viewModel::dismissError,
      title = { Text("Game resolution not changed") },
      text = { Text(message) },
      confirmButton = { TextButton(onClick = viewModel::dismissError) { Text("OK") } },
    )
  }
}

@Composable
private fun ShizukuStatus(state: ShizukuState, onAllow: () -> Unit, onOpenShizuku: () -> Unit) {
  val (message, action) =
    when (state) {
      ShizukuState.READY -> "Connected to Shizuku. Changes apply straight away." to null
      ShizukuState.NEEDS_ACCESS -> "Shizuku is running. Allow Pad Resolution in it to apply changes." to ("Allow" to onAllow)
      ShizukuState.NOT_RUNNING ->
        "Shizuku is not running, so changes can't be applied yet. Start it, or use a computer below." to
          ("Open Shizuku" to onOpenShizuku)
      ShizukuState.NOT_INSTALLED ->
        "Needs Shizuku, or a computer. Install Shizuku from the Play Store, or use the commands below." to null
    }
  Card(
    colors =
      CardDefaults.cardColors(
        containerColor =
          if (state == ShizukuState.READY) MaterialTheme.colorScheme.surfaceContainerHigh
          else MaterialTheme.colorScheme.secondaryContainer
      )
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      horizontalArrangement = Arrangement.spacedBy(16.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(message, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
      action?.let { (label, onClick) -> Button(onClick = onClick) { Text(label) } }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GameResolutionCard(row: GameResolutionRow, state: GameResolutionUiState, viewModel: GameResolutionViewModel) {
  val secondary = MaterialTheme.colorScheme.onSurfaceVariant
  val (width, height) = Downscale.sizeFor(row.ratio, state.native)
  val ready = state.shizuku == ShizukuState.READY
  OutlinedCard(modifier = Modifier.fillMaxWidth()) {
    Row(
      modifier = Modifier.padding(16.dp),
      horizontalArrangement = Arrangement.spacedBy(16.dp),
      verticalAlignment = Alignment.Top,
    ) {
      AppIcon(row.packageName)
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(row.label, style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Downscale.CHOICES.forEach { ratio ->
            FilterChip(
              selected = kotlin.math.abs(row.ratio - ratio) < 0.01f,
              onClick = { viewModel.setRatio(row.packageName, ratio) },
              enabled = !state.busy,
              label = { Text("${(ratio * 100).roundToInt()}%${equivalent(ratio)}") },
            )
          }
        }
        Text(
          when {
            row.needsRestart -> "Draws at $width × $height after a restart. The game was open when this changed."
            row.applied -> "Draws at $width × $height. The screen stays at full resolution."
            ready -> "Not applied yet."
            else -> "Saved. Draws at $width × $height once Shizuku applies it, or after the computer commands."
          },
          style = MaterialTheme.typography.bodyMedium,
          color = secondary,
        )
        if (row.alsoSwitchesScreen) {
          Text(
            "Also in the screen-switching games list below. Starting it with Play there lowers it twice.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          if (row.needsRestart && ready) {
            TextButton(onClick = { viewModel.restart(row.packageName) }, enabled = !state.busy) { Text("Restart game") }
          }
          TextButton(onClick = { viewModel.remove(row.packageName) }, enabled = !state.busy) { Text("Full resolution") }
        }
      }
    }
  }
}

/** The whole-screen mode each choice matches, so the numbers mean something. */
private fun equivalent(ratio: Float): String =
  when ((ratio * 100).roundToInt()) {
    75 -> " · like 1200p"
    60 -> " · like 1000p"
    50 -> " · like 800p"
    else -> ""
  }

/** The same changes as `adb` commands, for a computer connected with USB or wireless debugging. */
@Composable
private fun ComputerCommands(state: GameResolutionUiState, onToggle: () -> Unit) {
  val context = LocalContext.current
  val commands = state.computerCommands
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    TextButton(onClick = onToggle, modifier = Modifier.padding(0.dp)) {
      Text(if (state.showComputerCommands) "Hide computer commands" else "Use a computer instead")
    }
    if (state.showComputerCommands) {
      Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            if (commands.isEmpty()) {
              "Everything is applied, nothing to run. With USB debugging on, a computer can make the same " +
                "changes with adb, for example when Shizuku is not running."
            } else {
              "Connect the tablet to a computer with USB debugging (or wireless debugging) and run these. " +
                "The computer needs Android platform-tools installed."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          if (commands.isNotEmpty()) {
            SelectionContainer {
              Text(
                commands.joinToString("\n"),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
              )
            }
            OutlinedButton(
              onClick = {
                context.getSystemService(ClipboardManager::class.java)
                  .setPrimaryClip(ClipData.newPlainText("Game resolution commands", commands.joinToString("\n")))
              }
            ) {
              Text("Copy commands")
            }
          }
        }
      }
    }
  }
}
