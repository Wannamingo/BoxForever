package com.rfandango.haku_x.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ReportDeviceNameTest {
  @Test fun gammaOsUsesTheActualReadOnlyVendorIdentity() {
    assertEquals("Anbernic RG 476H", ReportDeviceName.describe("unknown", "GammaOS Full", "Anbernic", "RG 476H"))
    assertEquals("Anbernic RG477M", ReportDeviceName.describe("unknown", "GammaOS Full", "Anbernic", "RG477M"))
  }
  @Test fun aNormalModelIsNotReplacedByAVendorBoardCodename() {
    assertEquals("Samsung SM-G990B", ReportDeviceName.describe("Samsung", "SM-G990B", "Samsung", "board"))
  }
  @Test fun absentVendorFieldsKeepTheKnownSystemIdentityWithoutGuessing() {
    assertEquals("GammaOS Full", ReportDeviceName.describe("unknown", "GammaOS Full", null, ""))
    assertEquals("Android device", ReportDeviceName.describe(null, "unknown", null, "generic"))
  }
}
