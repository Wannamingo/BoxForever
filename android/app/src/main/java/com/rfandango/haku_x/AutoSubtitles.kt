package com.rfandango.haku_x

import com.rfandango.haku_x.data.TranslationProvider
import com.rfandango.haku_x.data.translationProvider
import kotlinx.coroutines.*
import com.rfandango.haku_x.data.ExperienceSetting as S
import com.rfandango.haku_x.data.ExperienceOptions as Options
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer

/** One bounded, non-blocking subtitle pipeline per running game. PixelCopy reads
 * only the SDL surface, so it never sees the translated text or touch controls. */
internal class AutoSubtitles(
  private val activity: NativeCoreActivity,
  private val surface: () -> SurfaceView?,
  private val playing: () -> Boolean,
  private val declined: () -> Unit,
) {
  private val handler = Handler(Looper.getMainLooper())
  private var session: Session? = null
  val enabled get() = session != null

  private data class Reading(val text:String,val confidence:Float,val small:Boolean)

  fun configure(on: Boolean, language: Int, region: Int, interval: Long, opts:Options, game:String) {
    val source = GameLanguage.source(language)
    if (on && session?.source == source && session?.region == region && session?.interval == interval && session?.opts == opts && session?.game == game) return
    close()
    if (on) {
      session = Session(source,region,interval,opts,game)
      session?.schedule(120)
    }
  }

  fun suspendDisplay() { session?.hide() }
  fun close() {
    val old = session
    session = null
    old?.dispose()
  }

  private inner class Session(val source: String, val region: Int, val interval: Long, val opts:Options,val game:String) {
    private val worker=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val scan=ScanPlan(region,Crop.custom(opts))
    private val vote=CaptionVote()
    private val ink=CaptionInk()
    private var mode=opts[S.TEXT_SOURCE]
    private val hybrid=HybridCues()
    private var speech:SpeechPipe?=null
    private val provider = opts.translationProvider
    private val savedOnly = provider == TranslationProvider.SAVED
    private lateinit var engine:GameTranslator
    private var uncertain=false
    private var lastRetry=-2000L
    private val target=OpusRoutes.targets[opts[S.TEXT_TARGET]]
    private val models = GameLanguage.models(activity,source,target,provider)
    private val feed = CaptionFeed()
    private val pressure=CaptionLoad()
    private var nextSample=0L
    private var drawnAt=0L
    private var drawnSource=""
    private val retire=Runnable {
      rendered=""
      drawnSource=""
      panel?.visibility=View.GONE
    }
    private var translator: TranslationClient? = null
    private var reader: TextRecognizer? = null
    private var prompt: AlertDialog? = null
    private var approved = false
    private var ready = false
    private var requesting = false
    private var busy = false
    private var buffer: Bitmap? = null
    private var generation = 0L
    private var failures = 0
    private var rendered = ""
    private var label: TextView? = null
    private var panel: LinearLayout? = null
    private val tick = Runnable { step() }
    private val expire = Runnable { hide(false) }
    private val valid get() = session === this && !activity.isFinishing && !activity.isDestroyed
    private val row = IntArray(1152)
    private var lastRequest = 0L
    private var observedAt = 0L

    fun schedule(delay: Long) {
      handler.removeCallbacks(tick)
      if (valid) handler.postDelayed(tick,delay)
    }

    private fun step() {
      if (!valid) return
      if (!playing()) {
        hide()
        schedule(400)
        return
      }
      if (!ready) {
        if (!requesting) prepare()
        return
      }
      val time=SystemClock.uptimeMillis()
      val opus = translator as? OpusTranslator
      if(time>=nextSample && opus!=null) {
        nextSample=time+1000L
        val speed=NativeCoreActivity.nativeGetFrameStats()?.let {
          com.rfandango.haku_x.data.EmulationSpeed.read(it,0).clockPercent
        }
        val reduced=pressure.update(speed)
        if(BuildConfig.DEBUG && opus.underLoad!=reduced) android.util.Log.d("BFCaptions","loadReduced=$reduced")
        opus.underLoad=reduced
      }
      speech?.play(true)
      if(mode==1) { schedule(120); return }
      if (busy) return
      val view = surface()
      if (view == null || !view.holder.surface.isValid) { hide(); schedule(450); return }
      val frame = view.holder.surfaceFrame
      val width = frame.width()
      val height = frame.height()
      if (width < 32 || height < 32) { hide(); schedule(450); return }
      val box = scan.rect(width,height)
      val sourceRect = Rect(box.x,box.y,box.right,box.bottom)
      val scale = minOf(1f, 1152f / sourceRect.width(), 480f / sourceRect.height())
      val w = (sourceRect.width() * scale).toInt().coerceAtLeast(1)
      val h = (sourceRect.height() * scale).toInt().coerceAtLeast(1)
      val old = buffer
      val image = if (old != null && old.width == w && old.height == h) old else {
        old?.recycle()
        Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).also { buffer=it }
      }
      busy = true
      lastRequest = SystemClock.uptimeMillis()
      val ticket = generation
      try {
        PixelCopy.request(view,sourceRect,image,{ result ->
          if (!valid || ticket != generation || !playing()) finish()
          else if (result != PixelCopy.SUCCESS) {
            hide()
            finish()
          } else recognize(image,ticket)
        },handler)
      } catch (_: RuntimeException) {
        hide()
        finish()
      }
    }

    private var status = ModelStatus.CHECKING
    private val retryPrompt = Runnable { showStatus() }

    private fun prepare() {
      requesting = true
      if(mode>0 && (source!="en" || !SpeechFiles.ready(activity))) {
        Toast.makeText(activity,R.string.tr_need,Toast.LENGTH_LONG).show()
        if(mode==1) { close(); declined(); return }
        mode=0
      }
      if(models == null) {
        runCatching { GameLanguage.initialize(activity); startReader() }.onFailure { fail() }
        return
      }
      models.check(approved) { state ->
        if (!valid) return@check
        status = state
        if (state == ModelStatus.READY) {
          prompt?.dismiss()
          startReader()
        } else if (state != ModelStatus.CHECKING || prompt != null) showStatus()
      }
    }

    private fun showStatus() {
      handler.removeCallbacks(retryPrompt)
      if (!valid || ready || status == ModelStatus.READY) return
      if (prompt == null && !playing()) {
        handler.postDelayed(retryPrompt,500)
        return
      }
      val window = prompt ?: AlertDialog.Builder(activity)
        .setTitle(R.string.bf_auto_subtitles)
        .setMessage(status.label)
        .setPositiveButton(R.string.bf_model_download,null)
        .setNegativeButton(android.R.string.cancel,null)
        .setOnDismissListener {
          prompt = null
          if (valid && status != ModelStatus.READY) { close(); declined() }
        }.show().also { prompt = it }
      window.setMessage(if (status == ModelStatus.MISSING) models?.confirmation else activity.getString(status.label))
      window.getButton(AlertDialog.BUTTON_POSITIVE).apply {
        visibility = if (status.busy) View.GONE else View.VISIBLE
        setText(status.action)
        setOnClickListener {
          if (status == ModelStatus.MISSING) approved = true
          prepare()
        }
      }
    }

    private fun startReader() {
      runCatching {
        translator = if(savedOnly) null else GameLanguage.client(activity,source,target,provider)
        engine=GameTranslator(CaptionBook(activity,game,source,target,provider),opts.enabled(S.TEXT_CACHE),translator)
        if(mode!=1) reader = GameLanguage.reader(source)
        if(mode>0) speech=SpeechPipe(activity,game,{ line ->
          if(valid && playing()) {
            val now=SystemClock.uptimeMillis()
            val spoken=CaptionCleanup.normalize(line)
            val chosen=if(mode==2) hybrid.speech(spoken,now) else spoken
            if(chosen!=null) {
              observedAt=now
              if(BuildConfig.DEBUG && mode==2) android.util.Log.d("BFSpeech","hybrid chose speech")
              feed.observe(chosen)
              publish()
            }
          }
        },{
          if(valid) {
            Toast.makeText(activity,R.string.tr_speech_fail,Toast.LENGTH_LONG).show()
            if(mode==1) { close(); declined() }
            else { speech=null; mode=0; hybrid.reset() }
          }
        })
        ready = true
        Toast.makeText(activity,R.string.bf_subtitle_started,Toast.LENGTH_SHORT).show()
        if (BuildConfig.DEBUG) android.util.Log.d("BFCaptions","start intervalMs=$interval region=$region source=$mode target=$target engine=${provider.logName}")
        schedule(0)
      }.onFailure { fail() }
    }

    // Sparse RGB samples skip identical stills. Force a fresh pass periodically
    // because a small changed glyph can lie between the sampled points.
    private fun signature(image: Bitmap): Long {
      var hash = 17L
      val stride = image.width.coerceAtMost(96)
      val rows = image.height.coerceAtMost(24)
      for (y in 0 until rows) {
        image.getPixels(row,0,image.width,0,(2*y+1)*image.height/(2*rows),image.width,1)
        for (x in 0 until stride) {
          val color = row[(2*x+1)*image.width/(2*stride)] and 0x00f8f8f8
          hash = hash * 31 + color
        }
      }
      return hash
    }

    private fun recognize(image: Bitmap, ticket: Long) {
      if (!feed.needsScan(signature(image),lastRequest)) { finish(); return }
      read(image,ticket,null)
    }

    private fun read(image: Bitmap,ticket:Long,first:Reading?) {
      runCatching {
        checkNotNull(reader).process(InputImage.fromBitmap(image,0)).addOnCompleteListener { task ->
          if (!valid || generation != ticket || !playing()) { finish(); return@addOnCompleteListener }
          if (!task.isSuccessful) {
            if(first!=null) accept(first) else errorFrame()
            finish()
            return@addOnCompleteListener
          }
          val raw=task.result.textBlocks.flatMap { it.lines }
          val lines=raw.mapNotNull { l -> l.boundingBox?.let { CaptionLine(l.text,it.left,it.top,it.right,it.bottom) } }
          val text=CaptionText.extract(lines,image.width,image.height,source=="ja")
          val confidence=raw.map { it.confidence }.average().toFloat().let { if(it.isNaN()) 0f else it }
          val now=Reading(text,confidence,lines.any { it.bottom-it.y<17 })
          val weak=text.isBlank() || confidence<.76f || now.small
          if(first==null && weak && opts.enabled(S.TEXT_INK) && lastRequest-lastRetry>=1400L) {
            lastRetry=lastRequest
            worker.launch {
              val enhanced=withContext(Dispatchers.Default) { runCatching { ink.enhance(image,now.small) }.getOrNull() }
              if(valid && ticket==generation && playing() && enhanced!=null) read(enhanced,ticket,now)
              else { if(valid && ticket==generation && playing()) accept(now); finish() }
            }
            return@addOnCompleteListener
          }
          accept(if(first==null || first.text.isBlank() ||
              (now.text.isNotBlank() && confidence>first.confidence+.025f && text.length*2>=first.text.length)) now else first)
          finish()
        }
      }.onFailure { errorFrame(); finish() }
    }

    private fun accept(reading:Reading) {
      val raw=CaptionCleanup.normalize(reading.text)
      val text=if(opts.enabled(S.TEXT_VOTE)) vote.choose(raw) else raw
      uncertain=raw.isNotEmpty() && (reading.confidence<.67f || text!=raw)
      scan.observe(text)
      if (text.isEmpty()) failures = 0
      val picked=if(mode==2) hybrid.visual(text,uncertain,SystemClock.uptimeMillis()) else text
      if (picked.isNotEmpty() && picked != feed.current) observedAt = lastRequest
      if(BuildConfig.DEBUG && text!=picked) android.util.Log.d("BFSpeech","hybrid used speech for scan")
      feed.observe(picked)
      if(feed.current.isEmpty()) vote.reset()
      publish()
    }

    private var translating:String?=null
    private var translationJob:Job?=null
    private fun cancelObsolete() {
      val old=translating ?: return
      if(old==feed.current) return
      translationJob?.cancel()
      translating=null
      feed.complete(old,null)
    }

    private fun publish() {
      if (!valid || !playing()) return
      cancelObsolete()
      val result = feed.rendered()
      if(result!=null) {
        handler.removeCallbacks(retire)
        if(rendered!=result || drawnSource!=feed.current) display(result)
        handler.removeCallbacks(expire)
        handler.postDelayed(expire,3500)
      } else if(rendered.isNotEmpty() && drawnSource!=feed.current) {
        handler.removeCallbacks(expire)
        handler.removeCallbacks(retire)
        val remaining=CaptionTiming.remaining(rendered.length,SystemClock.uptimeMillis()-drawnAt)
        if(remaining>0) handler.postDelayed(retire,remaining) else retire.run()
      }
      val request = feed.request() ?: return
      translating=request
      translationJob=worker.launch {
        val value=runCatching {
          engine.translateLive(request) { prefix ->
            if(valid && playing() && feed.current==request && translating==request && prefix!=rendered) {
              display(prefix,true)
            }
          }
        }.getOrNull()
        if(!isActive || !valid) return@launch
        translating=null
        feed.complete(request,value)
        if(BuildConfig.DEBUG && value!=null && request==feed.current) android.util.Log.d("BFCaptions",
          "complete captureToDisplayMs=${SystemClock.uptimeMillis()-observedAt}")
        if(value.isNullOrBlank()) {
          if(!savedOnly) errorFrame()
          else if(feed.current!=request) publish()
        } else {
          failures = 0
          if(playing()) publish() else hide()
        }
      }
    }

    private fun finish() {
      busy = false
      if (!valid) { buffer?.recycle(); buffer=null; return }
      val elapsed = SystemClock.uptimeMillis()-lastRequest
      schedule(com.rfandango.haku_x.data.PlayControls.nextScanDelay(scan.period(interval,opts.enabled(S.TEXT_ADAPT),elapsed,uncertain),elapsed))
    }

    private fun errorFrame() {
      hide()
      if (++failures >= 3) fail()
    }

    private fun fail() {
      if (!valid) return
      Toast.makeText(activity,R.string.bf_failed,Toast.LENGTH_LONG).show()
      close()
    }

    private fun dp(value: Int) = (value*activity.resources.displayMetrics.density + 0.5f).toInt()
    private fun display(value:String,partial:Boolean=false) {
      handler.removeCallbacks(retire)
      val first=drawnSource!=feed.current
      drawnSource=feed.current
      drawnAt=SystemClock.uptimeMillis()
      val host = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
      if (panel == null) {
        val textView = TextView(activity).apply {
          gravity = Gravity.CENTER
          setTextColor(when(opts[S.TEXT_COLOR]) { 1->0xffffdf54.toInt(); 2->0xff88ffcf.toInt(); else->Color.WHITE })
          textSize = 17f*opts[S.TEXT_FONT]/100f
          maxLines = 4
          ellipsize = android.text.TextUtils.TruncateAt.END
          setPadding(dp(12),dp(5),dp(12),dp(4))
        }
        label = textView
        val card = LinearLayout(activity).apply {
          orientation = LinearLayout.VERTICAL
          gravity = Gravity.CENTER_HORIZONTAL
          isClickable = false
          isFocusable = false
          background = GradientDrawable().apply {
            setColor(Color.argb(opts[S.TEXT_ALPHA]*255/100,26,30,36))
            cornerRadius = dp(12).toFloat()
          }
          addView(textView,LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,LinearLayout.LayoutParams.WRAP_CONTENT))
          if (provider == TranslationProvider.GOOGLE && source != target) addTranslationCredit(opts[S.GOOGLE_CREDIT])
        }
        panel = card
        val gravity=when(opts[S.TEXT_POS]) {2->Gravity.CENTER_VERTICAL;3->Gravity.TOP;else->Gravity.BOTTOM}
        host.addView(card,FrameLayout.LayoutParams(-2,-2,gravity or Gravity.CENTER_HORIZONTAL)
          .apply {
            topMargin=if(gravity==Gravity.TOP) dp(36) else 0
            bottomMargin = if(opts[S.TEXT_POS]==0 && scan.zone in listOf(0,4)) host.height / 5 else dp(12)
            leftMargin = dp(18)
            rightMargin = dp(18)
          })
      }
      label?.maxWidth = (host.width*0.84f).toInt().coerceAtLeast(dp(180))
      label?.text = value
      if (BuildConfig.DEBUG) label?.let { caption ->
        caption.post {
          if (valid && caption.text == value) {
            val layout = caption.layout ?: return@post
            val last = layout.lineCount - 1
            if (last >= 0) android.util.Log.d("BFCaptions",
              "layout chars=${value.length} width=${caption.width} height=${caption.height} lines=${last+1} ellipsis=${layout.getEllipsisCount(last)}")
          }
        }
      }
      if (BuildConfig.DEBUG) android.util.Log.d("BFCaptions",
        "${if(first) "shown" else "extended"} captureToDisplayMs=${SystemClock.uptimeMillis()-observedAt} cyrillic=${value.any { it in '\u0400'..'\u04ff' }} partial=$partial")
      rendered = value
      panel?.visibility = View.VISIBLE
    }

    fun hide(stopVoice:Boolean=true) {
      if(stopVoice) speech?.play(false)
      hybrid.reset()
      generation++
      scan.reset()
      vote.reset()
      uncertain=false
      feed.clearScreen()
      cancelObsolete()
      handler.removeCallbacks(retire)
      drawnSource=""
      rendered = ""
      handler.removeCallbacks(expire)
      panel?.visibility = View.GONE
    }

    fun dispose() {
      speech?.close()
      speech=null
      hide()
      handler.removeCallbacks(tick)
      handler.removeCallbacks(retryPrompt)
      worker.cancel()
      models?.close()
      prompt?.dismiss()
      prompt = null
      panel?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
      panel = null
      label = null
      if (BuildConfig.DEBUG) android.util.Log.d("BFCaptions","stop")
      reader?.close()
      translator?.close()
      if (!busy) { buffer?.recycle(); buffer=null }
    }
  }
}
