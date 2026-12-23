package com.rfandango.haku_x.online

import java.net.URI

internal object RoomInviteLinks {
  private val tokenPattern = Regex("[A-Za-z0-9_-]{43}")

  fun validToken(value: String): Boolean = tokenPattern.matches(value)

  fun token(link: String, origin: String): String? {
    val expected = runCatching { URI(origin) }.getOrNull() ?: return null
    val uri = runCatching { URI(link) }.getOrNull() ?: return null
    if (expected.host.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null || uri.rawUserInfo != null) {
      return null
    }

    val isLoopback = expected.scheme == "http" && expected.host == "127.0.0.1"
    val path = uri.rawPath ?: return null
    val candidate = when {
      (expected.scheme == "https" || isLoopback) && uri.scheme.equals(expected.scheme, ignoreCase = true) &&
        uri.host.equals(expected.host, ignoreCase = true) && effectivePort(uri) == effectivePort(expected) &&
        path.startsWith("/online/invite/") -> path.removePrefix("/online/invite/")
      isLoopback && uri.scheme == "boxforever-online-qa" && uri.host == "invite" && uri.port == -1 ->
        path.removePrefix("/")
      else -> null
    }
    return candidate?.takeIf(::validToken)
  }

  private fun effectivePort(uri: URI): Int = when {
    uri.port != -1 -> uri.port
    uri.scheme.equals("https", ignoreCase = true) -> 443
    else -> 80
  }
}
