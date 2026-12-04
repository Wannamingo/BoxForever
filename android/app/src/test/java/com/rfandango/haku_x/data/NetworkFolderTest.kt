package com.rfandango.haku_x.data

import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.*
import org.junit.Test

class NetworkFolderTest {
  @Test fun explorerPathAndSmbUrlIdentifyTheSameFolder() {
    val unc = NetworkFolder.parse("\\\\NAS\\Xbox Games\\100% + favourites\\", NetworkFolderKind.SMB)
    val url = NetworkFolder.parse("smb://nas:445/Xbox%20Games/100%25%20+%20favourites", NetworkFolderKind.SMB)
    assertNotNull(unc)
    assertEquals(unc, url)
    assertEquals("/Xbox Games/100% + favourites", unc?.address?.path)
  }

  @Test fun smbPathsRejectCredentialsAndEscapedSeparators() {
    for (input in listOf("smb://user:password@nas/Games", "smb://nas/share/..", "smb://nas/a%2Fb",
      "smb://nas/a%5Cb", "\\\\nas", "\\\\nas\\Games/Other", "\\\\?\\UNC\\nas\\Games")) {
      assertNull(input, NetworkFolder.parse(input, NetworkFolderKind.SMB))
    }
  }

  @Test fun smbFailuresDistinguishLoginReadPermissionsAndMissingShare() {
    val expected = mapOf(NtStatus.STATUS_LOGON_FAILURE to SmbFolderException.Reason.LOGIN,
      NtStatus.STATUS_ACCESS_DENIED to SmbFolderException.Reason.PERMISSION,
      NtStatus.STATUS_BAD_NETWORK_NAME to SmbFolderException.Reason.PATH)
    for ((status, reason) in expected) {
      val error = SMBApiException(status.value, SMB2MessageCommandCode.SMB2_TREE_CONNECT, "internal detail", null)
      val result = SmbFolderException.from(IOException("transport wrapper", error))
      assertEquals(reason, result.reason)
      assertFalse(result.toString().contains("internal detail"))
      assertFalse(result.diagnostic.contains("internal detail"))
    }
    assertEquals(SmbFolderException.Reason.CONNECTION, SmbFolderException.from(SocketTimeoutException()).reason)
  }
}
