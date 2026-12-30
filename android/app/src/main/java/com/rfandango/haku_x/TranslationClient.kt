package com.rfandango.haku_x

import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.io.Closeable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

internal interface ModelLoader : Closeable {
  val confirmation: String
  fun check(approved: Boolean, report: (ModelStatus) -> Unit)
}

internal interface TranslationClient : CaptionEngine, Closeable

internal class GoogleTranslator(source: String, target: String) : TranslationClient {
  private val client = if (source == target) null else Translation.getClient(
    TranslatorOptions.Builder().setSourceLanguage(source).setTargetLanguage(target).build()
  )

  override suspend fun translate(text: String): String {
    val translator = client ?: return text
    return suspendCancellableCoroutine { continuation ->
      translator.translate(text).addOnCompleteListener { result ->
        if (continuation.isActive) {
          if (result.isSuccessful) continuation.resume(result.result)
          else continuation.resumeWithException(result.exception ?: IllegalStateException("Translation failed"))
        }
      }
    }
  }

  override fun close() { client?.close() }
}
