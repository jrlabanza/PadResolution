package com.padtools.resolution.games

import android.content.Context
import com.padtools.resolution.display.DisplayConfig
import com.padtools.resolution.display.ShizukuSetup
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Android's own game downscaling: a game draws at a fraction of the screen's resolution and
 * Android stretches it to fill the screen. Unlike changing the whole display, the home screen
 * and other apps stay sharp, and the game is not restarted when the user switches away.
 *
 * Android only accepts these settings from the shell (`cmd game`), so they are applied through
 * Shizuku, or by the user from a computer with the commands [commandsFor] lists. They only work
 * for apps that declare themselves as games.
 */
object Downscale {
  /** The ratios offered, sharpest first. Android accepts 0.3 to 0.9 in steps of 0.05. */
  val CHOICES = listOf(0.9f, 0.75f, 0.6f, 0.5f, 0.4f)

  /** The size a game draws at with [ratio], in the panel's natural orientation. */
  fun sizeFor(ratio: Float, native: DisplayConfig): Pair<Int, Int> =
    (native.width * ratio).roundToInt() to (native.height * ratio).roundToInt()

  /** How Android writes a ratio on the command line: "0.5", "0.75". */
  fun format(ratio: Float): String = String.format(Locale.US, "%.2f", ratio).trimEnd('0').trimEnd('.')

  /** The shell commands that set [ratio] for [packageName], or turn downscaling off for null. */
  fun commandsFor(packageName: String, ratio: Float?): List<List<String>> =
    if (ratio == null) {
      listOf(
        listOf("cmd", "game", "set", "--downscale", "disable", packageName),
        listOf("cmd", "game", "mode", "standard", packageName),
      )
    } else {
      listOf(listOf("cmd", "game", "set", "--downscale", format(ratio), packageName))
    }

  /** The same commands as a computer runs them. */
  fun adbCommandsFor(packageName: String, ratio: Float?): List<String> =
    commandsFor(packageName, ratio).map { "adb shell " + it.joinToString(" ") }

  /**
   * The ratio Android is applying, read from `cmd game list-modes` and `list-configs`; null
   * when the game runs at full resolution.
   */
  fun parse(listModes: String, listConfigs: String): Float? {
    if (!listModes.contains("current mode: custom")) return null
    val ratio = Regex("""Scaling:([0-9.]+)""").find(listConfigs)?.groupValues?.get(1)?.toFloatOrNull()
    return ratio?.takeIf { it > 0f && it < 1f }
  }
}

/** The ratio the user chose for each game, kept so it can be put back if Android forgets it. */
class DownscaleStore(context: Context) {
  private val prefs = context.getSharedPreferences("downscale", Context.MODE_PRIVATE)

  fun all(): Map<String, Float> = prefs.all.mapNotNull { (key, value) -> (value as? Float)?.let { key to it } }.toMap()

  fun set(packageName: String, ratio: Float) = prefs.edit().putFloat(packageName, ratio).apply()

  fun remove(packageName: String) = prefs.edit().remove(packageName).apply()
}

/** Reads and changes Android's downscaling through Shizuku. */
class DownscaleController(private val shizuku: ShizukuSetup) {
  /** What Android is applying for [packageName] now. Fails when Shizuku cannot be reached. */
  suspend fun current(packageName: String): Result<Float?> {
    val modes = shizuku.run("cmd", "game", "list-modes", packageName).getOrElse { return Result.failure(it) }
    val configs = shizuku.run("cmd", "game", "list-configs", packageName).getOrElse { return Result.failure(it) }
    return Result.success(Downscale.parse(modes, configs))
  }

  /** Sets [ratio] for [packageName], or full resolution for null. */
  suspend fun apply(packageName: String, ratio: Float?): Result<Unit> {
    for (command in Downscale.commandsFor(packageName, ratio)) {
      shizuku.run(*command.toTypedArray()).onFailure { return Result.failure(it) }
    }
    return Result.success(Unit)
  }

  /** Closes [packageName], so it starts at its new resolution next time. */
  suspend fun close(packageName: String): Result<Unit> = shizuku.run("am", "force-stop", packageName).map {}
}
