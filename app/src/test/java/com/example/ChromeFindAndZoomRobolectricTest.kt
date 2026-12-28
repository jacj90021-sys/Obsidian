package com.example

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.example.engine.PageZoomScriptBuilder
import com.example.ui.components.FindInPageBar
import com.example.ui.components.PageZoomBar
import com.example.ui.theme.ObsidianBrowserTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChromeFindAndZoomRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun pageZoomScriptBuilder_presetsAndJsOutput() {
    assertEquals(50, PageZoomScriptBuilder.clampZoom(10))
    assertEquals(300, PageZoomScriptBuilder.clampZoom(500))
    assertEquals(110, PageZoomScriptBuilder.stepZoom(100, increase = true))
    assertEquals(90, PageZoomScriptBuilder.stepZoom(100, increase = false))
    assertEquals(50, PageZoomScriptBuilder.stepZoom(50, increase = false))
    assertEquals(300, PageZoomScriptBuilder.stepZoom(300, increase = true))
    assertEquals(5, PageZoomScriptBuilder.nearestPresetIndex(100))

    val zoomedScript = PageZoomScriptBuilder.buildApplyZoomScript(125)
    assertTrue(zoomedScript.contains("var target = '1.25';"))
    assertTrue(zoomedScript.contains("root.style.zoom"))

    val resetScript = PageZoomScriptBuilder.buildApplyZoomScript(100)
    assertTrue(resetScript.contains("var target = '';"))
  }

  @Test
  fun findInPageBar_matchesChromeStatusAndButtonStates() {
    var closed = false
    var nextClicked = 0
    var prevClicked = 0
    var active by mutableIntStateOf(0)
    var total by mutableIntStateOf(0)

    composeTestRule.setContent {
      ObsidianBrowserTheme(darkTheme = false) {
        var query by remember { mutableStateOf("") }
        FindInPageBar(
          query = query,
          activeMatch = active,
          totalMatches = total,
          onQueryChange = { query = it },
          onPrevClick = { prevClicked++ },
          onNextClick = { nextClicked++ },
          onCloseClick = { closed = true },
        )
      }
    }

    // Empty query: match counter hidden, prev/next disabled.
    composeTestRule.onNodeWithTag("find_status").assertDoesNotExist()
    composeTestRule.onNodeWithTag("find_prev_button").assertIsNotEnabled()
    composeTestRule.onNodeWithTag("find_next_button").assertIsNotEnabled()

    // Non-empty query with 0 matches: shows 0/0, buttons stay disabled.
    composeTestRule.onNodeWithTag("find_query_input").performTextInput("obsidian")
    composeTestRule.onNodeWithTag("find_status").assertIsDisplayed().assertTextEquals("0/0")
    composeTestRule.onNodeWithTag("find_prev_button").assertIsNotEnabled()
    composeTestRule.onNodeWithTag("find_next_button").assertIsNotEnabled()

    // Matches found: shows active/total, prev/next enabled.
    composeTestRule.runOnIdle {
      active = 2
      total = 5
    }
    composeTestRule.onNodeWithTag("find_status").assertTextEquals("2/5")
    composeTestRule.onNodeWithTag("find_prev_button").assertIsEnabled().performClick()
    composeTestRule.onNodeWithTag("find_next_button").assertIsEnabled().performClick()
    composeTestRule.onNodeWithTag("find_close_button").performClick()

    assertEquals(1, prevClicked)
    assertEquals(1, nextClicked)
    assertTrue(closed)
  }

  @Test
  fun pageZoomBar_stepResetAndBoundsWork() {
    var zoom by mutableIntStateOf(100)

    composeTestRule.setContent {
      ObsidianBrowserTheme(darkTheme = false) {
        PageZoomBar(
          zoomPercent = zoom,
          onZoomChange = { zoom = it },
          onDecreaseClick = { zoom = PageZoomScriptBuilder.stepZoom(zoom, increase = false) },
          onIncreaseClick = { zoom = PageZoomScriptBuilder.stepZoom(zoom, increase = true) },
          onResetClick = { zoom = PageZoomScriptBuilder.PAGE_ZOOM_DEFAULT },
        )
      }
    }

    // Default 100%: Reset disabled, +/- enabled.
    composeTestRule.onNodeWithTag("page_zoom_value_text").assertTextEquals("100%")
    composeTestRule.onNodeWithTag("page_zoom_reset_button").assertIsNotEnabled()
    composeTestRule.onNodeWithTag("page_zoom_decrease_button").assertIsEnabled()
    composeTestRule.onNodeWithTag("page_zoom_increase_button").assertIsEnabled()

    // Increase -> 110%, Reset enabled.
    composeTestRule.onNodeWithTag("page_zoom_increase_button").performClick()
    composeTestRule.onNodeWithTag("page_zoom_value_text").assertTextEquals("110%")
    composeTestRule.onNodeWithTag("page_zoom_reset_button").assertIsEnabled().performClick()
    composeTestRule.onNodeWithTag("page_zoom_value_text").assertTextEquals("100%")

    // Bounds disable respective buttons.
    composeTestRule.runOnIdle { zoom = PageZoomScriptBuilder.PAGE_ZOOM_MIN }
    composeTestRule.onNodeWithTag("page_zoom_decrease_button").assertIsNotEnabled()
    composeTestRule.onNodeWithTag("page_zoom_increase_button").assertIsEnabled()

    composeTestRule.runOnIdle { zoom = PageZoomScriptBuilder.PAGE_ZOOM_MAX }
    composeTestRule.onNodeWithTag("page_zoom_increase_button").assertIsNotEnabled()
    composeTestRule.onNodeWithTag("page_zoom_decrease_button").assertIsEnabled()
  }
}
