package com.rfandango.haku_x.data
import com.rfandango.haku_x.R

/** One resolver supplies both startup and live native controls; sentinels stay in the settings store. */
object PostShaders {
  const val VHS = 5
  val labels = intArrayOf(R.string.shader_off, R.string.shader_crt_light, R.string.shader_crt_soft,
    R.string.shader_ntsc, R.string.shader_temporal, R.string.shader_vhs)
  val modes = labels.indices.toList()
  fun label(mode: Int) = labels.getOrElse(mode) { labels[0] }

  val fields = listOf(ExperienceSetting.POST_MASK, ExperienceSetting.POST_MASK_SIZE,
    ExperienceSetting.POST_MASK_STRENGTH, ExperienceSetting.POST_SCANLINES,
    ExperienceSetting.POST_GLOW, ExperienceSetting.POST_BLUR, ExperienceSetting.POST_CURVATURE)
  val vhsFields = listOf(ExperienceSetting.VHS_COLOR_BLEED, ExperienceSetting.VHS_LINE_JITTER,
    ExperienceSetting.VHS_TAPE_NOISE)
  val allFields = listOf(ExperienceSetting.POST_SHADER) + fields + vhsFields
  fun parameters(mode: Int) = if (mode == VHS) vhsFields else fields
  fun visibleFields(mode: Int) = listOf(ExperienceSetting.POST_SHADER) + parameters(mode)
  val maskLabels = intArrayOf(R.string.shader_mask_none, R.string.shader_mask_stripes,
    R.string.shader_mask_dots, R.string.shader_mask_slots, R.string.shader_mask_diagonal, R.string.shader_mask_sparse)
  fun maskLabel(kind: Int) = maskLabels.getOrElse(kind) { maskLabels[0] }

  fun title(field: ExperienceSetting) = when (field) {
    ExperienceSetting.POST_SHADER -> R.string.shader_title
    ExperienceSetting.POST_MASK -> R.string.shader_mask_type
    ExperienceSetting.POST_MASK_SIZE -> R.string.shader_mask_size
    ExperienceSetting.POST_MASK_STRENGTH -> R.string.shader_mask_strength
    ExperienceSetting.POST_SCANLINES -> R.string.shader_scanline_strength
    ExperienceSetting.POST_GLOW -> R.string.shader_glow
    ExperienceSetting.POST_BLUR -> R.string.shader_blur
    ExperienceSetting.POST_CURVATURE -> R.string.shader_curvature
    ExperienceSetting.VHS_COLOR_BLEED -> R.string.shader_vhs_color_bleed
    ExperienceSetting.VHS_LINE_JITTER -> R.string.shader_vhs_line_jitter
    ExperienceSetting.VHS_TAPE_NOISE -> R.string.shader_vhs_tape_noise
    else -> error("Not a shader control: $field")
  }

  private fun defaults(mode: Int) = when (mode) {
    2 -> intArrayOf(1, 1, 18, 30, 12, 0, 6)
    4 -> intArrayOf(1, 1, 14, 24, 0, 0, 3)
    else -> intArrayOf(1, 1, 14, 24, 0, 0, 0)
  }

  fun presetValue(field: ExperienceSetting, mode: Int): Int = when (field) {
    ExperienceSetting.VHS_COLOR_BLEED -> 55
    ExperienceSetting.VHS_LINE_JITTER -> 35
    ExperienceSetting.VHS_TAPE_NOISE -> 25
    else -> defaults(mode)[fields.indexOf(field).also { require(it >= 0) }]
  }
  fun followsPreset(options: ExperienceOptions, field: ExperienceSetting) = options[field] == field.default
  fun value(options: ExperienceOptions, field: ExperienceSetting) =
    if (followsPreset(options, field)) presetValue(field, options[ExperienceSetting.POST_SHADER]) else options[field]

  /** Existing JNI slots 3, 4 and 6 carry VHS color bleed, jitter and noise in VHS mode. */
  fun controls(options: ExperienceOptions, fastForwardVhs: Boolean = false): IntArray {
    val mode = if (fastForwardVhs) VHS else options[ExperienceSetting.POST_SHADER]
    if (mode == VHS) return intArrayOf(mode, 0, 1, value(options, ExperienceSetting.VHS_COLOR_BLEED),
      value(options, ExperienceSetting.VHS_LINE_JITTER), 0, value(options, ExperienceSetting.VHS_TAPE_NOISE), 0)
    return intArrayOf(mode, *fields.map { value(options, it) }.toIntArray())
  }
  fun argument(options: ExperienceOptions) = "postshader=" + controls(options).joinToString(",")
  fun calibrationSuffix(options: ExperienceOptions) =
    if (options[ExperienceSetting.POST_SHADER] == 0) "" else "|postshader=v2:" + controls(options).joinToString(",")
}

/** A paused-game dialog changes only a draft until Apply. Null explicitly restores global inheritance. */
class PostShaderDraft(private val base: ExperienceOptions, private val global: ExperienceOptions) {
  private val edits = linkedMapOf<ExperienceSetting, Int?>()
  val changes: Map<ExperienceSetting, Int?> get() = edits.toMap()
  fun options() = ExperienceOptions(base.values + edits.mapValues { (field, value) -> value ?: global[field] })
  fun set(field: ExperienceSetting, value: Int?) {
    require(field in PostShaders.allFields)
    edits[field] = value?.let(field::sanitize)
  }
  fun preset() { PostShaders.parameters(options()[ExperienceSetting.POST_SHADER]).forEach { set(it, it.default) } }
  fun inherit() { PostShaders.allFields.forEach { set(it, null) } }
}
