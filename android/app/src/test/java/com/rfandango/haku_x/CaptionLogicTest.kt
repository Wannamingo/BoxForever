package com.rfandango.haku_x

import com.rfandango.haku_x.data.ExperienceSetting as S
import com.rfandango.haku_x.data.ExperienceOptions as Options

import org.junit.Test
import org.junit.Assert.*

class CaptionLogicTest {
 @Test fun englishDialogue() {
   assertEquals("We must get back! It's late.",CaptionCleanup.english("WE MUST GET BACK!IT ' S LATE."))
   assertEquals("HUD 101",CaptionCleanup.english("HUD 101"))
   assertEquals("Hello, Jack.",CaptionCleanup.english("Hello,Jack."))
   assertEquals("Энн",CaptionCleanup.glossary("5553004C.2")["Ann"])
   assertTrue(CaptionCleanup.glossary("12345678.2").isEmpty())
 }
 @Test fun smallDifferencesRequireAgreement() {
   val v=CaptionVote()
   val line="Look at this place, Jack!"
   assertEquals(line,v.choose(line))
   assertEquals(line,v.choose("Look at th1s place, Jack!"))
   assertEquals(line,v.choose(line))
   assertEquals("Look out!",v.choose("Look out!"))
   assertFalse(CaptionVote.similar("No","Go"))
 }
 @Test fun correctionAndReset() {
   val v=CaptionVote()
   v.choose("Hello thene!")
   v.choose("Hello there!")
   assertEquals("Hello there!",v.choose("Hello there!"))
   v.reset()
   assertEquals("Hello thene!",v.choose("Hello thene!"))
 }
 @Test fun cadenceAndAutoSearch() {
   val p=ScanPlan(3,Crop.custom(Options()))
   assertEquals(700L,p.period(700,false,10,false))
   repeat(2){p.observe("")}
   assertEquals(1,p.zone)
   p.observe("hello")
   assertEquals(300L,p.period(700,true,100,false))
   assertEquals(1200L,p.period(700,true,380,false))
   assertEquals(220L,p.period(700,true,100,true))
   assertEquals(Crop(0,620,1280,1000),Crop.custom(Options()).pixels(1280,1000))
 }
 @Test fun invalidAreaStillHasPositiveSize() {
   val o=Options(mapOf(S.TEXT_X to 85,S.TEXT_R to 17,S.TEXT_Y to 85,S.TEXT_B to 20))
   assertEquals(Crop(85,85,100,95),Crop.custom(o))
 }
 @Test fun termsAndCorrections() {
   val list=PhraseList.parse("Jack = Джек\n!Come back = Вернись")
   val mem=CaptionMemory(list.terms,list.fixed,mapOf("Come back" to "Назад"))
   assertEquals("Вернись",mem.lookup("Come back"))
   assertEquals("Джек, stop!",CaptionCleanup.prepare("JACK, stop!",list.terms))
   assertEquals("Jacket",CaptionCleanup.prepare("Jacket",list.terms))
   assertTrue(runCatching { PhraseList.parse("missing separator") }.isFailure)
 }
 @Test fun noiseCorrections() {
   assertEquals("Look here!",CaptionCleanup.normalize("L0ok   here !"))
   assertEquals("place",CaptionCleanup.normalize("pIace"))
   assertEquals("10:01",CaptionCleanup.normalize("10:01"))
 }
}
