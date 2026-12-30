package com.rfandango.haku_x

import com.rfandango.haku_x.data.TranslationProvider
import com.rfandango.haku_x.data.translationProvider
import kotlinx.coroutines.*
import com.rfandango.haku_x.data.ExperienceSetting as S
import com.rfandango.haku_x.data.ExperienceOptions as Options
import android.app.AlertDialog
import android.graphics.Bitmap
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer

/** Surface-only capture, held in memory. All callbacks run on the main thread.
 * Model downloads require a separate confirmation and never contain frame data. */
internal class ScreenTranslation(
  private val activity: NativeCoreActivity,
  private val capture: ((Bitmap?) -> Unit) -> Unit,
  private val pause: (Boolean) -> Unit,
) {
  private var dialog: AlertDialog? = null
  private var models: ModelLoader? = null
  private var ocr: TextRecognizer? = null
  private var translator: TranslationClient? = null
  private val active get() = dialog?.isShowing == true && !activity.isDestroyed && !activity.isFinishing
  private val padding = (16 * activity.resources.displayMetrics.density).toInt()
  private val message = TextView(activity).apply {
    textSize = 17f
    setPadding(padding,padding,padding,padding)
    setText(R.string.bf_reading)
  }
  fun dismiss(): Boolean {
    val current = dialog ?: return false
    current.dismiss()
    return true
  }

  private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)

  fun open(index: Int, stop: Boolean,opts:Options,game:String) {
    val source = GameLanguage.source(index)
    val provider = opts.translationProvider
    val target=OpusRoutes.targets[opts[S.TEXT_TARGET]]
    val panel = LinearLayout(activity).apply {
      orientation = LinearLayout.VERTICAL
      addView(ScrollView(activity).apply { addView(message) },LinearLayout.LayoutParams(-1,-2,1f))
    }
    val credit = if (provider == TranslationProvider.GOOGLE && source != target) {
      val dark = (activity.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES
      panel.addTranslationCredit(opts[S.GOOGLE_CREDIT], dark).apply { visibility = android.view.View.GONE }
    } else null
    val window = AlertDialog.Builder(activity)
      .setTitle(if (credit != null) R.string.tr_google_action else R.string.bf_translate)
      .setView(panel)
      .setPositiveButton(android.R.string.ok,null)
      .setNegativeButton(R.string.bf_close,null)
      .setOnDismissListener {
        dialog = null
        scope.cancel()
        models?.close()
        ocr?.close()
        translator?.close()
        if (stop && !activity.isDestroyed && !activity.isFinishing) pause(false)
      }.show()
    dialog = window
    val download = window.getButton(AlertDialog.BUTTON_POSITIVE)
    download.visibility = android.view.View.GONE
    if (stop) pause(true)
    val book=CaptionBook(activity,game,source,target,provider)
    val cache=opts.enabled(S.TEXT_CACHE)
    val loader = GameLanguage.models(activity,source,target,provider)
    if(loader == null) {
      runCatching {
        GameLanguage.initialize(activity)
        read(source,GameTranslator(book,cache,null))
      }.onFailure { fail() }
      return
    }
    models = loader
    var approved = false
    fun checkModels() {
      loader.check(approved) { state ->
        if (!active) return@check
        if (state == ModelStatus.READY) {
          download.visibility = android.view.View.GONE
          runCatching {
            val client = GameLanguage.client(activity,source,target,provider)
            translator = client
            read(source,GameTranslator(book,cache,client)) { credit?.visibility = android.view.View.VISIBLE }
          }.onFailure { fail() }
        } else {
          message.text=if(state==ModelStatus.MISSING) loader.confirmation else activity.getString(state.label)
          download.visibility = if (state.busy) android.view.View.GONE else android.view.View.VISIBLE
          download.setText(state.action)
          download.setOnClickListener {
            if (state == ModelStatus.MISSING) approved = true
            checkModels()
          }
        }
      }
    }
    checkModels()
  }

  private fun fail() {
    if (active) message.setText(R.string.bf_failed)
  }

  private fun read(source: String, client: CaptionEngine, shown: () -> Unit = {}) {
    message.setText(R.string.bf_reading)
    capture { frame ->
      if (frame == null) { fail(); return@capture }
      if (!active) { frame.recycle(); return@capture }
      runCatching {
        val reader = GameLanguage.reader(source)
        ocr = reader
        reader.process(InputImage.fromBitmap(frame,0)).addOnCompleteListener { result ->
          frame.recycle()
          if (!active) return@addOnCompleteListener
          if (!result.isSuccessful) { fail(); return@addOnCompleteListener }
          val text = result.result.textBlocks.joinToString("\n") { it.text }.trim().take(4000)
          if (text.isEmpty()) message.setText(R.string.bf_no_text)
          else scope.launch {
            val value=runCatching { client.translate(text) }.getOrNull()
            if(active) {
              if(value.isNullOrEmpty()) message.setText(R.string.tr_missing)
              else { message.text=value; shown() }
            }
          }
        }
      }.onFailure { frame.recycle(); fail() }
    }
  }

}
