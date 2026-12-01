package com.padtools.resolution.ui.main

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.padtools.resolution.display.DisplayConfig
import com.padtools.resolution.display.DisplayController
import com.padtools.resolution.display.ShizukuSetup
import com.padtools.resolution.display.ShizukuState
import com.padtools.resolution.games.Downscale
import com.padtools.resolution.games.DownscaleController
import com.padtools.resolution.games.DownscaleStore
import com.padtools.resolution.games.GameStore
import com.padtools.resolution.games.InstalledApp
import com.padtools.resolution.games.RunningApps
import com.padtools.resolution.games.appLabel
import com.padtools.resolution.games.isInstalled
import com.padtools.resolution.games.launchIntent
import com.padtools.resolution.games.launchableApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs
import rikka.shizuku.Shizuku

/** One game with a render resolution of its own. */
data class GameResolutionRow(
  val packageName: String,
  val label: String,
  /** The share of the screen's resolution the game draws at, 0.4 to 0.9. */
  val ratio: Float,
  /** True once Android was seen applying [ratio]; false when it could not be checked. */
  val applied: Boolean,
  /** The game was open when its resolution changed, so it only shows after a restart. */
  val needsRestart: Boolean,
  /** The game is also in the list that switches the whole screen for it. */
  val alsoSwitchesScreen: Boolean,
)

data class GameResolutionUiState(
  val native: DisplayConfig,
  val shizuku: ShizukuState = ShizukuState.NOT_INSTALLED,
  val rows: List<GameResolutionRow> = emptyList(),
  /** Games to choose from while the picker is open; null while it is closed. */
  val picker: List<InstalledApp>? = null,
  /** Commands to run on a computer: changes that Shizuku has not applied yet, or every row. */
  val computerCommands: List<String> = emptyList(),
  val showComputerCommands: Boolean = false,
  val busy: Boolean = false,
  val error: String? = null,
)

/**
 * Per-game render resolution with Android's game downscaling, applied through Shizuku. What the
 * user chose is kept, so it is put back if Android forgets it (after a restart, for example)
 * the next time the app opens with Shizuku running.
 */
class GameResolutionViewModel(application: Application) : AndroidViewModel(application) {
  private val shizuku = ShizukuSetup(application)
  private val downscale = DownscaleController(shizuku)
  private val store = DownscaleStore(application)
  private val screenGames = GameStore(application)
  private val runningApps = RunningApps(application)
  private val syncing = Mutex()

  /** Games whose resolution changed while they were open, until they are restarted. */
  private val changedWhileOpen = mutableSetOf<String>()

  /** Games Android was seen applying the chosen ratio for. */
  private val confirmed = mutableSetOf<String>()

  private val _uiState = MutableStateFlow(GameResolutionUiState(native = DisplayController(application).nativeConfig()))
  val uiState: StateFlow<GameResolutionUiState> = _uiState.asStateFlow()

  private val onShizukuStarted = Shizuku.OnBinderReceivedListener { refresh() }
  private val onShizukuStopped = Shizuku.OnBinderDeadListener { refresh() }
  private val onShizukuAccess = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }

  init {
    Shizuku.addBinderReceivedListenerSticky(onShizukuStarted)
    Shizuku.addBinderDeadListener(onShizukuStopped)
    Shizuku.addRequestPermissionResultListener(onShizukuAccess)
  }

  override fun onCleared() {
    Shizuku.removeBinderReceivedListener(onShizukuStarted)
    Shizuku.removeBinderDeadListener(onShizukuStopped)
    Shizuku.removeRequestPermissionResultListener(onShizukuAccess)
  }

  /**
   * Re-reads Shizuku and, when it is ready, makes Android match what the user chose: puts back
   * settings Android forgot, finishes removals made while Shizuku was off, and picks up games
   * set up from a computer.
   */
  fun refresh() {
    viewModelScope.launch {
      syncing.withLock {
        forgetUninstalled()
        val state = shizuku.state()
        if (state == ShizukuState.READY) syncWithAndroid()
        publish(state)
      }
    }
  }

  /**
   * Drops games that were uninstalled. Android forgets their downscaling along with the app, so
   * there is nothing to undo, only the saved choice to remove.
   */
  private fun forgetUninstalled() {
    for (packageName in store.all().keys.filterNot { isInstalled(getApplication(), it) }) {
      store.remove(packageName)
      confirmed -= packageName
      changedWhileOpen -= packageName
    }
  }

  private suspend fun syncWithAndroid() {
    for ((packageName, ratio) in store.all()) {
      if (ratio == TURN_OFF) {
        if (downscale.apply(packageName, null).isSuccess) store.remove(packageName)
        continue
      }
      val current = downscale.current(packageName).getOrNull()
      if (current != null && sameRatio(current, ratio)) {
        confirmed += packageName
      } else if (downscale.apply(packageName, ratio).isSuccess) {
        confirmed += packageName
      }
    }
    // A game set up from a computer appears here too, so it can be changed or undone.
    val known = store.all().keys
    for (game in installedGames().filter { it.packageName !in known }) {
      val current = downscale.current(game.packageName).getOrNull() ?: continue
      store.set(game.packageName, current)
      confirmed += game.packageName
    }
  }

  fun openPicker() {
    viewModelScope.launch {
      val known = store.all().filterValues { it != TURN_OFF }.keys
      _uiState.update { it.copy(picker = installedGames().filter { app -> app.packageName !in known }) }
    }
  }

  fun closePicker() = _uiState.update { it.copy(picker = null) }

  fun add(packageName: String) {
    _uiState.update { it.copy(picker = null) }
    setRatio(packageName, DEFAULT_RATIO)
  }

  fun setRatio(packageName: String, ratio: Float) {
    store.set(packageName, ratio)
    confirmed -= packageName
    change(packageName) { downscale.apply(packageName, ratio) }
  }

  /** Back to full resolution. Without Shizuku the removal is finished the next time it runs. */
  fun remove(packageName: String) {
    confirmed -= packageName
    changedWhileOpen -= packageName
    if (shizuku.state() != ShizukuState.READY) {
      store.set(packageName, TURN_OFF)
      publish(shizuku.state())
      return
    }
    change(packageName) { downscale.apply(packageName, null).onSuccess { store.remove(packageName) } }
  }

  /** Closes the game and opens it again, so it starts at its new resolution. */
  fun restart(packageName: String) {
    viewModelScope.launch {
      _uiState.update { it.copy(busy = true) }
      val result = downscale.close(packageName)
      if (result.isSuccess) {
        changedWhileOpen -= packageName
        launchIntent(getApplication(), packageName)?.let { open ->
          getApplication<Application>().startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
      }
      _uiState.update { it.copy(busy = false, error = result.exceptionOrNull()?.message) }
      publish(shizuku.state())
    }
  }

  fun requestShizukuAccess() = shizuku.requestAccess()

  fun openShizukuIntent(): Intent? = shizuku.openShizukuIntent()

  fun toggleComputerCommands() = _uiState.update { it.copy(showComputerCommands = !it.showComputerCommands) }

  fun dismissError() = _uiState.update { it.copy(error = null) }

  private fun change(packageName: String, apply: suspend () -> Result<Unit>) {
    viewModelScope.launch {
      syncing.withLock {
        if (shizuku.state() == ShizukuState.READY) {
          _uiState.update { it.copy(busy = true) }
          val result = apply()
          if (result.isSuccess) {
            if (store.all()[packageName] != null) confirmed += packageName
            if (runningApps.isRunning(packageName) == true) changedWhileOpen += packageName
          }
          _uiState.update { it.copy(busy = false, error = result.exceptionOrNull()?.message) }
        }
        publish(shizuku.state())
      }
    }
  }

  private fun publish(state: ShizukuState) {
    val app = getApplication<Application>()
    changedWhileOpen.retainAll { runningApps.isRunning(it) != false }
    val saved = store.all()
    val rows =
      saved
        .filterValues { it != TURN_OFF }
        .map { (packageName, ratio) ->
          GameResolutionRow(
            packageName = packageName,
            label = appLabel(app, packageName),
            ratio = ratio,
            applied = packageName in confirmed,
            needsRestart = packageName in changedWhileOpen,
            alsoSwitchesScreen = screenGames.modeFor(packageName) != null,
          )
        }
        .sortedBy { it.label.lowercase() }
    // Without Shizuku, every setting may need a computer; with it, only failed ones do.
    val commands =
      saved
        .filter { (packageName, ratio) -> state != ShizukuState.READY || ratio == TURN_OFF || packageName !in confirmed }
        .flatMap { (packageName, ratio) ->
          Downscale.adbCommandsFor(packageName, ratio.takeIf { it != TURN_OFF })
        }
    _uiState.update { it.copy(shizuku = state, rows = rows, computerCommands = commands) }
  }

  private suspend fun installedGames(): List<InstalledApp> =
    withContext(Dispatchers.Default) { launchableApps(getApplication()).filter { it.isGame } }

  private fun sameRatio(a: Float, b: Float) = abs(a - b) < 0.01f

  private companion object {
    /** 75%: the same sharpness as 1200p, a safe first step. */
    const val DEFAULT_RATIO = 0.75f

    /** Saved in place of a ratio for a removal Shizuku could not do yet. */
    const val TURN_OFF = -1f
  }
}
