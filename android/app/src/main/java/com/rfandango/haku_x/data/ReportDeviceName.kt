package com.rfandango.haku_x.data

/** Custom GSIs can replace the system identity while preserving the read-only vendor identity. */
internal object ReportDeviceName {
  fun describe(manufacturer: String?, model: String?, vendorManufacturer: String?, vendorModel: String?): String {
    fun clean(value: String?) = value?.trim()?.takeUnless {
      it.isEmpty() || it.equals("unknown", true) || it.equals("generic", true) || it.equals("mainline", true)
    }?.replace(Regex("[\\p{Cntrl}]"), " ")?.take(100)
    val system = clean(model)
    val generic = system == null || system.contains("GammaOS", true) || system.equals("GSI", true)
    val chosenModel = if (generic) clean(vendorModel) ?: system else system
    val maker = if (generic) clean(vendorManufacturer) ?: clean(manufacturer)
      else clean(manufacturer) ?: clean(vendorManufacturer)
    return listOfNotNull(maker, chosenModel).distinct().joinToString(" ").ifBlank { "Android device" }.take(100)
  }
}
