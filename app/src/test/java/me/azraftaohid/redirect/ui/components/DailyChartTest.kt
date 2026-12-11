package me.azraftaohid.redirect.ui.components

import me.azraftaohid.redirect.domain.model.DailyClickPoint
import org.junit.Assert.assertEquals
import org.junit.Test

class DailyChartTest {
  @Test
  fun barMode_mapsEachSlotToItsBar() {
    // 4 bars over 400 px: slots [0,100), [100,200), [200,300), [300,400].
    val at = { x: Float -> chartIndexAt(x, width = 400f, count = 4, isBarMode = true) }
    assertEquals(0, at(0f))
    assertEquals(0, at(99.9f))
    assertEquals(1, at(100f))
    assertEquals(1, at(149f))
    assertEquals(2, at(250f))
    assertEquals(3, at(399f))
  }

  @Test
  fun barMode_clampsOutsideTheChart() {
    assertEquals(0, chartIndexAt(-20f, width = 400f, count = 4, isBarMode = true))
    assertEquals(3, chartIndexAt(400f, width = 400f, count = 4, isBarMode = true))
    assertEquals(3, chartIndexAt(900f, width = 400f, count = 4, isBarMode = true))
  }

  @Test
  fun barMode_singlePoint_isAlwaysIndexZero() {
    assertEquals(0, chartIndexAt(0f, width = 400f, count = 1, isBarMode = true))
    assertEquals(0, chartIndexAt(399f, width = 400f, count = 1, isBarMode = true))
  }

  @Test
  fun lineMode_keepsTheNearestPointMapping() {
    // 41 points over 400 px: one point every 10 px, snapping to the nearest.
    val at = { x: Float -> chartIndexAt(x, width = 400f, count = 41, isBarMode = false) }
    assertEquals(0, at(4f))
    assertEquals(1, at(6f))
    assertEquals(20, at(200f))
    assertEquals(40, at(400f))
    assertEquals(40, at(500f))
    assertEquals(0, at(-5f))
  }

  @Test
  fun description_summarizesRangeTotalAndFirstPeak() {
    val points = listOf(
      DailyClickPoint("2026-01-01", 2),
      DailyClickPoint("2026-01-02", 5),
      DailyClickPoint("2026-01-03", 5),
    )
    assertEquals("Daily clicks 2026-01-01–2026-01-03: total 12, peak 5 on 2026-01-02", dailyChartDescription(points))
  }
}
