package com.rfandango.haku_x

import java.io.*
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class CompactDecoderTest {
 @get:Rule val folder=TemporaryFolder()
 private fun plan(wrong:Boolean=false):InputStream {
   val buffer=ByteArrayOutputStream()
   DataOutputStream(buffer).use {
     it.write(MessageDigest.getInstance("SHA-256").digest((if(wrong)"bad" else "cat!").toByteArray()))
     it.writeInt(4);it.writeInt(2)
     it.writeInt(2);it.writeInt(3)
     it.writeInt(-1);it.writeInt(1);it.writeByte(33)
   }
   return buffer.toByteArray().inputStream()
 }
 @Test fun transformAndReuse() {
   val original=folder.newFile(CompactDecoder.original)
   original.writeText("a cat")
   val output=CompactDecoder.prepare(folder.root,plan())
   assertEquals("cat!",output.readText())
   assertEquals(output,CompactDecoder.prepare(folder.root,plan()))
   assertEquals("a cat",original.readText())
 }
 @Test fun badDigestDoesNotInstall() {
   folder.newFile(CompactDecoder.original).writeText("a cat")
   assertTrue(runCatching { CompactDecoder.prepare(folder.root,plan(true)) }.isFailure)
   assertEquals(1,folder.root.listFiles()!!.size)
 }
 @Test fun allPacksHaveRecipe() {
   for(id in opusCatalog.keys) assertTrue(File("src/main/assets/opus/$id.int8").length() in 40..100000)
 }
}
