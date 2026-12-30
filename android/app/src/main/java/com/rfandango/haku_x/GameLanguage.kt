package com.rfandango.haku_x

import com.rfandango.haku_x.data.TranslationProvider
import android.content.Context
import com.google.mlkit.common.MlKit
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.rfandango.haku_x.data.PlayControls

/** MlKitInitProvider initializes the main process. The game runs separately. */
internal object GameLanguage {
  private var initialized = false
  fun source(index: Int) = PlayControls.languages.getOrElse(index) { "en" }
  fun initialize(context: Context) {
    if (!initialized && android.app.Application.getProcessName() != context.packageName) {
      MlKit.initialize(context.applicationContext)
      initialized = true
    }
  }
  fun models(context: Context, source: String, target: String, provider: TranslationProvider): ModelLoader? =
    when (provider) {
      TranslationProvider.OPUS -> TranslationModels(context,source,target)
      TranslationProvider.GOOGLE -> GoogleModels(context,source,target)
      TranslationProvider.SAVED -> null
    }

  fun client(context: Context, source: String, target: String, provider: TranslationProvider): TranslationClient {
    initialize(context)
    return when (provider) {
      TranslationProvider.OPUS -> OpusTranslator(context,source,target)
      TranslationProvider.GOOGLE -> GoogleTranslator(source,target)
      TranslationProvider.SAVED -> error("Saved phrases do not use a model")
    }
  }
  fun reader(source: String) = if (source == "ja")
    TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    else TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
}
