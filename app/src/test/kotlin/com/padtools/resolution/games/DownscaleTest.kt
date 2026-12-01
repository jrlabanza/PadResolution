package com.padtools.resolution.games

import com.padtools.resolution.display.DisplayConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownscaleTest {
  private val pocoPadM1 = DisplayConfig(1600, 2560, 320)

  @Test
  fun ratiosAreWrittenTheWayAndroidAcceptsThem() {
    assertEquals("0.5", Downscale.format(0.5f))
    assertEquals("0.75", Downscale.format(0.75f))
    assertEquals("0.6", Downscale.format(0.6f))
    assertEquals("0.9", Downscale.format(0.9f))
  }

  @Test
  fun commandsSetAndClearTheGame() {
    assertEquals(
      listOf("adb shell cmd game set --downscale 0.5 com.HoYoverse.Nap"),
      Downscale.adbCommandsFor("com.HoYoverse.Nap", 0.5f),
    )
    assertEquals(
      listOf(
        "adb shell cmd game set --downscale disable com.HoYoverse.Nap",
        "adb shell cmd game mode standard com.HoYoverse.Nap",
      ),
      Downscale.adbCommandsFor("com.HoYoverse.Nap", null),
    )
  }

  @Test
  fun sizesFollowTheRatio() {
    assertEquals(800 to 1280, Downscale.sizeFor(0.5f, pocoPadM1))
    assertEquals(1200 to 1920, Downscale.sizeFor(0.75f, pocoPadM1))
  }

  /** Output copied from the POCO Pad M1. */
  @Test
  fun androidsAnswerIsRead() {
    val custom = "com.miHoYo.bh3oversea current mode: custom, available game modes: [standard,custom]"
    val configs =
      "com.miHoYo.bh3oversea interventions: \n" +
        "[Name:com.miHoYo.bh3oversea Modes: {4=[Game Mode:4,Scaling:0.5,Use Angle:false,Fps:,Loading Boost Duration:-1]}]"
    assertEquals(0.5f, Downscale.parse(custom, configs)!!, 0.001f)

    val standard = "com.miHoYo.bh3oversea current mode: standard, available game modes: [standard,custom]"
    assertNull(Downscale.parse(standard, configs))
    assertNull(Downscale.parse(custom, "com.miHoYo.bh3oversea interventions: \n No intervention found for package com.miHoYo.bh3oversea"))
    // "disable" is stored as -1.
    assertNull(Downscale.parse(custom, "[Name:x Modes: {4=[Game Mode:4,Scaling:-1.0,Use Angle:false]}]"))
  }
}
