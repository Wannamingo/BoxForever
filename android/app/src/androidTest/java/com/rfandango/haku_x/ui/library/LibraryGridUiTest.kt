package com.rfandango.haku_x.ui.library

import android.net.Uri
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import com.rfandango.haku_x.data.LibraryPosition
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.LibraryPresentation
import com.rfandango.haku_x.data.LibraryView
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LibraryGridUiTest {
  @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
  private val games = List(21) { i ->
    val uri = Uri.parse("content://library.fixture/$i")
    Game("Title $i", uri, "", 0L, uri)
  }
  private val calls = mutableListOf<Pair<Uri, Boolean>>()
  private lateinit var pad: LibraryGamepad
  private lateinit var focus: LibraryGridFocus
  private lateinit var grid: LazyGridState
  private val delayed = mutableStateOf<Int?>(null)
  private var time = 10L

  private fun press(code: Int) {
    val t = ++time
    for (event in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
      assertTrue(pad.dispatch(KeyEvent(t, t, event, code, 0), true))
    }
  }

  private fun setup(mode: LibraryView = LibraryView.COVERS, start: Int = 6) {
    val initial = FocusRequester()
    ui.setContent {
      val scope = rememberCoroutineScope()
      pad = remember { LibraryGamepad(scope).apply { enabled = true } }
      grid = rememberLazyGridState()
      val list = mode == LibraryView.LIST
      val scale = if (list) 1f else if (mode == LibraryView.SHOWCASE) 1.025f else 1.045f
      focus = rememberLibraryGridFocus(pad, grid, games, true, false, scale, games, mode, "",
        null, null, false, {}, {}, { g, details -> calls.add(g.uri to details) })
      // Capture the common parent. Capturing just the LazyGrid would mask overflow.
      Column(Modifier.width(300.dp).background(Color.Black).testTag("root")) {
        Spacer(Modifier.fillMaxWidth().height(40.dp).background(Color.Black))
        LazyVerticalGrid(GridCells.Fixed(4), state = grid,
          contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.fillMaxWidth().height(202.dp).testTag("grid")
            .libraryOutline(grid, focus, games, scale, 53.dp, Color.Magenta,
              mode == LibraryView.SHOWCASE, if (list) Color.Magenta else null)
        ) {
          itemsIndexed(games, key = { _, game -> game.uri.toString() }) { i, game ->
            val requester = remember { if (i == start) initial else FocusRequester() }
            if (delayed.value != i) focus.register(game.uri, requester)
            Box(Modifier.fillMaxWidth().height(80.dp).testTag("item$i")
              .focusRequester(requester).onFocusChanged { focus.changed(game.uri, it.isFocused) }.focusable()) {
              Spacer(Modifier.size(24.dp).background(Color.DarkGray))
            }
          }
        }
        Spacer(Modifier.fillMaxWidth().height(40.dp).background(Color.Black))
      }
    }
    ui.runOnIdle { assertTrue(initial.requestFocus()) }
    ui.onNodeWithTag("item$start").assertIsFocused()
  }

  @Test fun queuedInputBindsToLogicalCardAndWaitsForRegistration() {
    delayed.value = 11
    setup()
    ui.mainClock.autoAdvance = false
    ui.runOnUiThread {
      press(KeyEvent.KEYCODE_DPAD_DOWN)
      press(KeyEvent.KEYCODE_DPAD_RIGHT)
      press(KeyEvent.KEYCODE_BUTTON_Y)
      assertEquals(games[11].uri, focus.selection)
    }
    ui.mainClock.advanceTimeBy(208)
    ui.runOnUiThread {
      assertTrue(calls.isEmpty())
      delayed.value = null
    }
    ui.mainClock.autoAdvance = true
    ui.waitUntil(2000) { calls.isNotEmpty() }
    ui.onNodeWithTag("item11").assertIsFocused()
    ui.runOnIdle {
      assertEquals(listOf(games[11].uri to true), calls)
      assertNull(focus.pending)
    }
  }

  @Test fun supersededLaunchAndStaleCleanupDoNothing() {
    setup()
    ui.runOnIdle {
      press(KeyEvent.KEYCODE_DPAD_DOWN)
      val old = checkNotNull(focus.pending)
      press(KeyEvent.KEYCODE_BUTTON_A)
      press(KeyEvent.KEYCODE_DPAD_UP)
      val latest = checkNotNull(focus.pending)
      focus.finish(old, true)
      assertSame(latest, focus.pending)
      press(KeyEvent.KEYCODE_ENTER)
    }
    ui.waitUntil(2000) { calls.isNotEmpty() }
    ui.onNodeWithTag("item6").assertIsFocused()
    ui.runOnIdle { assertEquals(listOf(games[6].uri to false), calls) }
  }

  @Test fun stickNeutralDoesNotOutliveNewCommand() {
    setup(start = 2)
    ui.runOnIdle {
      val handler = checkNotNull(pad.grid)
      handler.stick(true)
      handler.stick(false)
      val neutral = checkNotNull(focus.pending)
      press(KeyEvent.KEYCODE_DPAD_DOWN)
      focus.finish(neutral, false)
      assertEquals(games[6].uri, focus.selection)
    }
    ui.onNodeWithTag("item6").assertIsFocused()
  }

  @Test fun cancelBeforeRegistrationDropsActionAndPending() {
    delayed.value = 10
    setup()
    ui.runOnIdle {
      press(KeyEvent.KEYCODE_DPAD_DOWN)
      press(KeyEvent.KEYCODE_DPAD_CENTER)
      pad.reset()
      delayed.value = null
    }
    ui.mainClock.advanceTimeBy(600)
    ui.runOnIdle {
      assertTrue(calls.isEmpty())
      assertNull(focus.pending)
      assertNull(focus.pressed)
    }
  }

  @Test fun newStickGestureInvalidatesNeutralAndItsDetails() {
    setup()
    ui.runOnIdle {
      val handler = checkNotNull(pad.grid)
      handler.stick(true)
      handler.stick(false)
      val old = checkNotNull(focus.pending)
      press(KeyEvent.KEYCODE_MENU)
      handler.stick(true)
      focus.finish(old, true)
      assertEquals(GridOwner.STICK, focus.pending?.owner)
      handler.stick(false)
    }
    ui.waitForIdle()
    ui.runOnIdle {
      assertTrue(calls.isEmpty())
      assertNull(focus.pending)
      assertEquals(games[6].uri, focus.current)
    }
  }

  private fun clip(mode: LibraryView, bottom: Boolean = false) {
    setup(mode, if (bottom) 6 else 2)
    if (bottom) {
      ui.runOnIdle { press(KeyEvent.KEYCODE_DPAD_DOWN) }
      ui.onNodeWithTag("item10").assertIsFocused()
    }
    ui.runOnIdle { grid.requestScrollToItem(0, with(ui.density) { 38.dp.roundToPx() }) }
    ui.waitForIdle()
    val root = ui.onNodeWithTag("root")
    val top = ui.onNodeWithTag("grid").fetchSemanticsNode().boundsInRoot.top -
      root.fetchSemanticsNode().boundsInRoot.top
    val end = top + ui.onNodeWithTag("grid").fetchSemanticsNode().boundsInRoot.height
    val pixels = root.captureToImage().toPixelMap()
    var inside = 0
    var outside = 0
    for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
      val c = pixels[x, y]
      if (c.red > .8f && c.green < .2f && c.blue > .8f) {
        if (y < top.toInt() || y >= end.toInt()) outside++ else inside++
      }
    }
    assertTrue("outline must remain visible inside the viewport", inside > 0)
    assertEquals("outline crossed a viewport edge", 0, outside)
  }

  @Test fun pulseClipsAtBottom() = clip(LibraryView.COVERS, true)
  @Test fun listClipsAtBottom() = clip(LibraryView.LIST, true)
  @Test fun pulseClipsOnlyTheOutline() = clip(LibraryView.COVERS)
  @Test fun showcaseClipsOnlyTheOutline() = clip(LibraryView.SHOWCASE)
  @Test fun listClipsFillBorderAndStripe() = clip(LibraryView.LIST)
}

/** Exercise the real seven presentations. No XML library, disc, or native session is involved. */
@OptIn(ExperimentalTestApi::class)
class LibraryViewInputTest {
  @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

  private fun roundTrip(mode: LibraryView, count: Int = 21, letters: Boolean = false) {
    val items = List(count) { i ->
      val uri = Uri.parse("content://library.fixture/$i")
      val title = if (!letters) "Title $i" else when (i) {
        0 -> "1"
        in 1..4 -> "Alpha"
        else -> "Яблоко"
      }
      Game(title, uri, "", 0L, uri)
    }
    val start = items.first().uri.toString()
    val calls = mutableListOf<Uri>()
    val feed = mutableStateOf(items)
    lateinit var pad: LibraryGamepad
    val isGrid = mode.isCoverGrid || mode == LibraryView.LIST
    val scrollX = mode == LibraryView.BOXES || mode == LibraryView.PERSPECTIVE
    val prefs = LibraryPresentation(ui.activity)
    ui.setContent {
      val scope = rememberCoroutineScope()
      pad = remember { LibraryGamepad(scope).apply { refreshControllers() } }
      val input = LocalInputModeManager.current
      DisposableEffect(input) {
        input.requestInputMode(InputMode.Keyboard)
        onDispose { }
      }
      GameList(
        games = feed.value, favorites = emptySet(), info = emptyMap(), icons = emptyMap(),
        unavailable = emptySet(), onLaunch = { error("unexpected launch") },
        onOpenGame = { g, _ -> calls.add(g.uri) }, onLoadState = { _, _, _ -> error("unexpected load") },
        resolveDisc = { null }, libraryView = mode, coverSize = 1, presentation = prefs,
        coverRevision = 0, gridState = rememberLazyGridState(), query = "", recentOnly = false,
        returningGame = start, carouselCoverSize = 1, libraryHaptics = false, gamepad = pad,
        controlsAvailable = true, returnPosition = LibraryPosition(start, "ALL", null, "", null, 0, true),
        restoreReady = true, onRestored = {}, toToolbar = {}, onDrumIndex = {},
      )
    }
    ui.waitUntil(2500) { ui.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
    var clock = 100L
    fun send(code: Int, key: Key) {
      if (isGrid) ui.runOnIdle {
        val t = ++clock
        for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP))
          assertTrue(pad.dispatch(KeyEvent(t, t, a, code, 0), true))
      } else ui.onNode(isFocused()).performKeyInput { pressKey(key) }
      ui.mainClock.advanceTimeBy(420)
      ui.waitForIdle()
    }
    if (letters) {
      repeat(2) {
        ui.runOnIdle { assertTrue(checkNotNull(pad.onLetter).invoke(1)) }
        ui.mainClock.advanceTimeBy(420)
        ui.waitForIdle()
      }
      send(KeyEvent.KEYCODE_MENU, Key.Menu)
      assertEquals(listOf(items[5].uri), calls)
      return
    }
    if (scrollX) {
      send(KeyEvent.KEYCODE_DPAD_RIGHT, Key.DirectionRight)
      // Reorder with the same count. The current item, not the numerical slot, should survive.
      ui.runOnIdle { feed.value = items.reversed() }
      send(KeyEvent.KEYCODE_BUTTON_Y, Key.ButtonY)
      assertEquals(listOf(items[1].uri), calls)
      return
    }
    send(KeyEvent.KEYCODE_DPAD_DOWN, Key.DirectionDown)
    send(KeyEvent.KEYCODE_DPAD_UP, Key.DirectionUp)
    send(KeyEvent.KEYCODE_BUTTON_Y, Key.ButtonY)
    assertEquals(listOf(items[0].uri), calls)
  }

  @Test fun compactLetterGroupsUseUriAfterArrangement() = roundTrip(LibraryView.LIST, letters = true)
  @Test fun singleArc() = roundTrip(LibraryView.ARC, 1)
  @Test fun twoReel() = roundTrip(LibraryView.REEL, 2)
  @Test fun threeArc() = roundTrip(LibraryView.ARC, 3)
  @Test fun shortGrid() = roundTrip(LibraryView.COVERS, 10)
  @Test fun largeShowcase() = roundTrip(LibraryView.SHOWCASE, 200)
  @Test fun mediumList() = roundTrip(LibraryView.LIST, 53)
  @Test fun twoBoxes() = roundTrip(LibraryView.BOXES, 2)
  @Test fun pulse() = roundTrip(LibraryView.COVERS)
  @Test fun showcase() = roundTrip(LibraryView.SHOWCASE)
  @Test fun compact() = roundTrip(LibraryView.LIST)
  @Test fun boxes() = roundTrip(LibraryView.BOXES)
  @Test fun perspective() = roundTrip(LibraryView.PERSPECTIVE)
  @Test fun arc() = roundTrip(LibraryView.ARC)
  @Test fun filmstrip() = roundTrip(LibraryView.REEL)
}
