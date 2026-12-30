package com.rfandango.haku_x

import android.app.AlertDialog
import android.widget.TextView
import android.widget.Toast
import com.rfandango.haku_x.data.*

internal class PauseGraphics(private val host:NativeCoreActivity,
    private val showMenuDialog:(AlertDialog.Builder)->AlertDialog) {
  fun show(key:String,sessionDriver:String,running:Map<String,String>) = with(host) {
    val settings=GameSettingsProvider.limits(this,key) ?: run {
      Toast.makeText(this,R.string.extra_save_failed,Toast.LENGTH_LONG).show()
      return@with
    }
    val panel=android.widget.LinearLayout(this).apply {
      orientation=android.widget.LinearLayout.VERTICAL
      setPadding(32,16,32,16)
    }
    fun slider(maximum:Int,position:Int,label:(Int)->String):android.widget.SeekBar {
      val title=TextView(this)
      panel.addView(title)
      val bar=android.widget.SeekBar(this).apply {
        max=maximum
        progress=position
        title.text=label(progress)
        setOnSeekBarChangeListener(object:android.widget.SeekBar.OnSeekBarChangeListener {
          override fun onProgressChanged(b:android.widget.SeekBar,v:Int,user:Boolean) { title.text=label(v) }
          override fun onStartTrackingTouch(b:android.widget.SeekBar) {}
          override fun onStopTrackingTouch(b:android.widget.SeekBar) {}
        })
      }
      panel.addView(bar)
      return bar
    }
    val scales=com.rfandango.haku_x.data.RenderScale.choices
    val rates=(listOf(0)+(30..120 step 5)+settings.first).distinct().sorted()
    val fps=slider(rates.lastIndex,rates.indexOf(settings.first)) {
      if(rates[it]==0) getString(R.string.settings_fps_no_limit) else "${rates[it]} FPS"
    }
    val scale=slider(scales.lastIndex,scales.indexOf(settings.second)) { "${scales[it]}×" }
    val store=ExperienceStore(this)
    val auto=store.effective(key).enabled(ExperienceSetting.AUTO_PERFORMANCE)
    panel.addView(TextView(this).apply { text=sessionDriver+"\n"+getString(R.string.live327)+" · "+
      (running[GameSetting.FPS_LIMIT.key]?.takeUnless { it=="0" }?.plus(" FPS") ?: getString(R.string.settings_fps_no_limit))+" · "+
      (running[GameSetting.RENDER_SCALE.key]?.plus("×") ?: getString(R.string.renderer_dynamic)) + if(auto) "\n"+getString(R.string.manual327) else "" })
    if(store.effective(key).enabled(ExperienceSetting.DYNAMIC))
      panel.addView(TextView(this).apply { setText(R.string.pause_dynamic327) })
    showMenuDialog(AlertDialog.Builder(this).setTitle(R.string.graphics327)
      .setView(android.widget.ScrollView(this).apply { addView(panel) })
      .setNegativeButton(android.R.string.cancel,null)
      .setPositiveButton(android.R.string.ok) { _,_ ->
        val ok=runCatching {
          val cap=rates[fps.progress].takeUnless { it==settings.first }
          val size=scales[scale.progress].takeUnless { it==settings.second }
          if(cap==null && size==null) return@setPositiveButton
          check(GameSettingsProvider.graphics(this,key,cap,size))
          if(auto) store.set(ExperienceSetting.AUTO_PERFORMANCE,0,key)
        }.isSuccess
        Toast.makeText(this,if(ok) R.string.game_restart_fps_hint else R.string.extra_save_failed,Toast.LENGTH_LONG).show()
      })
  }

}
