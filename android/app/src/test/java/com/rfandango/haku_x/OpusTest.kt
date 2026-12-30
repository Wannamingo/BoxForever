package com.rfandango.haku_x

import org.junit.Test
import org.junit.Assert.*
import java.io.File

class OpusTest {
 @Test fun targetSelection() {
   assertEquals("ru",OpusRoutes.targets[0])
   assertEquals("en-ru",OpusRoutes.route("en","ru").single().id)
   for(t in listOf("es","pt","fr","it"))
     assertEquals("en-ROMANCE",OpusRoutes.route("en",t).single().id)
   assertEquals("en-de",OpusRoutes.route("en","de").single().id)
   assertEquals(listOf("de-en","en-ru"),OpusRoutes.route("de","ru").map { it.id })
   assertEquals("es-ru",OpusRoutes.route("es","ru").single().id)
   assertTrue(OpusRoutes.route("en","en").isEmpty())
 }
 @Test fun packagedLexicons() {
   for(pack in opusCatalog.values) {
     val lex=OpusLexicon(File("src/main/assets/opus/${pack.id}.lex").inputStream())
     val tokens=lex.encode("Hello, Jack!")
     assertEquals(0L,tokens.last())
     assertTrue(lex.start>50000)
     if(pack.id=="en-ru") assertEquals("Hello, Jack!",lex.decode(tokens.dropLast(1).map { it.toInt() }))
     if(pack.id=="en-ROMANCE") {
       assertEquals(45L,lex.encode("Hello!","pt")[0])
       assertEquals(16L,lex.encode("Hello!","es")[0])
     }
   }
 }
 @Test fun allPairPaths() {
   for(s in com.rfandango.haku_x.data.PlayControls.languages)
     for(t in OpusRoutes.targets) {
       val path=OpusRoutes.route(s,t)
       assertEquals(s==t,path.isEmpty())
       assertTrue(path.size<=2)
       assertTrue(path.all { it.bytes>0 && it.encoderHash.length==64 && it.decoderHash.length==64 })
     }
 }
 @Test fun typesetApostrophesUseTheSameTokens() {
   val lex=OpusLexicon(File("src/main/assets/opus/fr-ru.lex").inputStream())
   assertArrayEquals(lex.encode("Il faut sortir d'ici !"),lex.encode("Il faut sortir d’ici !"))
 }
 @Test fun splitDialogue() {
   assertEquals(listOf("Look out!","We can make it.","Mr. Jones?"),
     OpusSentences.parts("- Look out! We can make it. Mr. Jones?"))
   assertEquals(3,OpusSentences.parts("a".repeat(599)).size)
   assertEquals(228L,OpusRoutes.estimate(OpusRoutes.route("en","ru").single().bytes))
 }
}
