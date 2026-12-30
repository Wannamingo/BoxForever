package com.rfandango.haku_x

import org.json.JSONArray
import org.junit.Test
import org.junit.Assert.*

class SpeechLinesTest {
  @Test fun partialAndFinal() {
    val speech=SpeechLines()
    val open=JSONArray("""[{"type":"partial","open":[{"text":"Hold"},{"text":"on"}],"tail":[{"text":"Jack"}]}]""")
    assertNull(speech.take(open,10))
    assertNull(speech.take(open,980))
    val done=JSONArray("""[{"type":"commit","words":[{"text":"Hold"},{"text":"on"},{"text":"!" ,"join":true}]}]""")
    assertEquals("Hold on!",speech.take(done,1010))
    assertNull(speech.take(done,2010))
    assertEquals("Hold on!",speech.take(done,5700))
  }

  @Test fun unstableEndingIsNotPublished() {
    val lines=SpeechLines()
    fun partial(tail:String)=JSONArray("""[{"type":"partial","open":[{"text":"Come"},{"text":"on!"}],"tail":[{"text":"We"},{"text":"$tail"}]}]""")
    assertNull(lines.take(partial("cannot"),100))
    assertEquals("Come on!",lines.take(partial("can"),450))
    assertNull(lines.take(partial("can"),1100))
    val done=JSONArray("""[{"type":"commit","words":[{"text":"We"},{"text":"can!"}]}]""")
    assertEquals("We can!",lines.take(done,1200))
    assertNull(lines.take(partial("can"),2400))
  }

  @Test fun longSpeechShowsOnlyConfirmedPrefix() {
    val lines=SpeechLines()
    val p=JSONArray("""[{"type":"partial","tail":[{"text":"We"},{"text":"are"},{"text":"all"},{"text":"ready"},{"text":"for"},{"text":"the"},{"text":"new"},{"text":"journey"}]}]""")
    assertNull(lines.take(p,100))
    assertNull(lines.take(p,3000))
    assertEquals("We are all ready",lines.take(p,3400))
  }

  @Test fun noiseIsNotSpeech() {
    val lines=SpeechLines()
    assertNull(lines.take(JSONArray("""[{"type":"partial","tail":[{"text":"One"}]},{"type":"commit","words":[{"text":"..."}]}]"""),50))
    assertNull(lines.take(JSONArray("[]"),1800))
  }
}
