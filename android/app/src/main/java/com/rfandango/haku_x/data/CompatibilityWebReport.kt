package com.rfandango.haku_x.data

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.rfandango.haku_x.BuildConfig
import com.rfandango.haku_x.R
import org.json.JSONObject
import java.net.URI
import java.util.Base64

internal object CompatibilityWebReport {
  private val base by lazy { catalogUri(BuildConfig.COMPATIBILITY_CATALOG_URL, BuildConfig.DEBUG) }
  val available: Boolean get() = base != null
  private val titleKey = Regex("([0-9A-F]{8})\\.(\\d{1,15})")

  data class Draft(
    val name: String?,
    val key: String,
    val version: String? = null,
    val device: String? = null,
    val android: String? = null,
    val ramMb: Int? = null,
    val readProfile: String? = null,
    val start: String? = null,
  )

  internal fun catalogUri(value: String, allowLoopback: Boolean): URI? = runCatching {
    val uri = URI(value)
    if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null)
      return null
    val loopback = allowLoopback && uri.scheme == "http" && uri.host in setOf("localhost", "127.0.0.1")
    uri.takeIf { uri.scheme == "https" || loopback }
  }.getOrNull()

  internal fun url(destination: URI, draft: Draft): String {
    val title = titleKey.matchEntire(draft.key)?.groupValues
      ?.takeUnless { it[1] == "00000000" }
    val json = JSONObject().put("schema_version", 1)
      .put("game_name", draft.name?.take(160))
      .put("title_id", title?.get(1))
      .put("xbe_revision", title?.get(2))
      .put("version", draft.version?.take(80))
      .put("device", draft.device?.take(100))
      .put("android", draft.android?.take(30))
      .put("ram_mb", draft.ramMb)
      .put("read_profile", draft.readProfile)
      .put("start", draft.start)
    val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toString().toByteArray(Charsets.UTF_8))
    return destination.toASCIIString() + "#submit=" + encoded
  }

  fun confirmation(context: Context, draft: Draft): AlertDialog.Builder = AlertDialog.Builder(context)
    .setTitle(R.string.compatibility_web_report_title)
    .setMessage(R.string.compatibility_web_report_intro)
    .setNegativeButton(android.R.string.cancel, null)
    .setPositiveButton(R.string.compatibility_web_report_open) { _, _ ->
      val destination = base ?: return@setPositiveButton
      runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url(destination, draft)))) }
        .onFailure { Toast.makeText(context, R.string.compatibility_web_report_failed, Toast.LENGTH_LONG).show() }
    }
}
