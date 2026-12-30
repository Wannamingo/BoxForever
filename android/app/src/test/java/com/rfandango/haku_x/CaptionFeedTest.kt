package com.rfandango.haku_x

import com.rfandango.haku_x.data.ExperienceOptions
import com.rfandango.haku_x.data.ExperienceSetting
import com.rfandango.haku_x.data.HotkeyAction
import org.junit.Assert.*
import org.junit.Test

class CaptionFeedTest {
  @Test fun optInAndBandBounds() {
    val opts = ExperienceOptions()
    assertFalse(opts.enabled(ExperienceSetting.AUTO_SUBTITLES))
    assertEquals(0,opts[ExperienceSetting.SUBTITLE_REGION])
    assertFalse(HotkeyAction.AUTO_SUBTITLES.held)
    assertTrue(ExperienceSetting.SUBTITLE_REGION.accepts(4))
    assertFalse(ExperienceSetting.SUBTITLE_REGION.accepts(5))
    assertEquals(CaptionBand(620,1000),CaptionBand.forRegion(1000,0))
    assertEquals(CaptionBand(310,690),CaptionBand.forRegion(1000,1))
    assertEquals(CaptionBand(0,380),CaptionBand.forRegion(1000,2))
    assertEquals(CaptionBand(0,1),CaptionBand.forRegion(1,0))
  }

  @Test fun stillsAreSkippedButAlwaysRechecked() {
    val feed = CaptionFeed()
    assertTrue(feed.needsScan(5,0))
    assertFalse(feed.needsScan(5,700))
    assertTrue(feed.needsScan(5,1900))
    assertTrue(feed.needsScan(4,2000))
    feed.clearScreen()
    assertTrue(feed.needsScan(4,2050))
  }

  @Test fun slowTranslationNeverReplacesLaterDialogue() {
    val feed = CaptionFeed()
    feed.observe("One")
    assertEquals("One",feed.request())
    feed.observe("Two")
    feed.observe("Three")
    assertNull(feed.request())
    feed.complete("One","Один")
    assertNull(feed.rendered())
    assertEquals("Three",feed.request())
    feed.complete("Three","Три")
    assertEquals("Три",feed.rendered())
    feed.observe("One")
    assertEquals("Один",feed.rendered())
    assertNull(feed.request())
  }

  @Test fun lateResultsStayHiddenAndFailedRequestsRetry() {
    val feed = CaptionFeed()
    feed.observe("One")
    feed.request()
    feed.clearScreen()
    feed.complete("One","Один")
    assertNull(feed.rendered())
    feed.observe("Two")
    feed.request()
    feed.complete("Two",null)
    assertEquals("Two",feed.request())
  }

  @Test fun transientEmptyFrameDoesNotFlicker() {
    val feed = CaptionFeed()
    feed.observe("Hello")
    feed.request()
    feed.complete("Hello","Привет")
    feed.observe("")
    assertEquals("Привет",feed.rendered())
    feed.observe("")
    assertNull(feed.rendered())
    assertNull(feed.request())
  }

  @Test fun cacheIsBoundedToSession() {
    val feed = CaptionFeed()
    repeat(49) {
      feed.observe("line $it")
      feed.complete(feed.request()!!,"строка $it")
    }
    feed.observe("line 0")
    assertEquals("line 0",feed.request())
    val other = CaptionFeed()
    other.observe("line 48")
    assertNull(other.rendered())
  }

  @Test fun rightHandFragmentsAreKeptButSeparateHudIsNot() {
    val first = CaptionLine("Could you bring the",100,80,480,112)
    val next = CaptionLine("red",502,79,590,111)
    val last = CaptionLine("bag?",616,81,698,112)
    val second = CaptionLine("The one by the door.",145,126,644,154)
    val hud = CaptionLine("Pts",5,83,27,105)
    assertEquals("Could you bring the red bag? The one by the door.",
      CaptionText.extract(listOf(second,last,hud,next,first),800,160,false))
  }

  @Test fun readsDialogInOrderAndRejectsHudAndCounters() {
    val a = CaptionLine("Hello    again,",200,60,604,80)
    val b = CaptionLine("my friend.",300,84,504,104)
    val fps = CaptionLine("FPS 60",0,5,85,19)
    val count = CaptionLine("13:59",320,104,480,124)
    assertEquals("Hello again, my friend.",CaptionText.extract(listOf(b,count,fps,a),800,160,false))
    assertEquals("",CaptionText.extract(listOf(count,fps),800,160,false))
    assertEquals("",CaptionText.extract(listOf(a),800,160,true))
    assertEquals("行こう",CaptionText.extract(listOf(a.copy(text="行こう")),800,160,true))
  }
}
