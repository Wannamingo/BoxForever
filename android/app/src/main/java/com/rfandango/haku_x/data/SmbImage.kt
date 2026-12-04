package com.rfandango.haku_x.data

import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.auth.NtlmAuthenticator
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.share.DiskShare
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

internal class SmbFolderException(val reason: Reason, val diagnostic: String = reason.name) : IOException("SMB folder: $reason") {
  enum class Reason { CONNECTION, LOGIN, PERMISSION, PATH, OTHER }

  companion object {
    fun from(error: Exception): SmbFolderException {
      if (error is SmbFolderException) return error
      val causes = generateSequence<Throwable>(error) { it.cause }.take(8).toList()
      val reason = causes.firstNotNullOfOrNull {
        when (it) {
          is SmbFolderException -> it.reason
          is SMBApiException -> when (it.status) {
            NtStatus.STATUS_LOGON_FAILURE, NtStatus.STATUS_PASSWORD_EXPIRED, NtStatus.STATUS_ACCOUNT_DISABLED,
            NtStatus.STATUS_LOGON_TYPE_NOT_GRANTED -> Reason.LOGIN
            NtStatus.STATUS_ACCESS_DENIED -> Reason.PERMISSION
            NtStatus.STATUS_BAD_NETWORK_NAME, NtStatus.STATUS_BAD_NETWORK_PATH, NtStatus.STATUS_OBJECT_NAME_NOT_FOUND,
            NtStatus.STATUS_OBJECT_PATH_NOT_FOUND -> Reason.PATH
            else -> null
          }
          is UnknownHostException, is ConnectException, is NoRouteToHostException, is SocketTimeoutException ->
            Reason.CONNECTION
          else -> null
        }
      }
      val diagnostic = causes.joinToString("/") {
        if (it is SMBApiException) it.status.name else {
          val origin = it.stackTrace.firstOrNull()
          "${it.javaClass.simpleName}@${origin?.className}.${origin?.methodName}:${origin?.lineNumber}"
        }
      }
      return SmbFolderException(reason ?: Reason.OTHER, diagnostic)
    }
  }
}

/** SMB2/3 only. All remote handles are opened with read rights and FILE_OPEN. */
internal class SmbTree(folder: NetworkFolder, login: NetworkLogin) : Closeable {
  data class Entry(val name: String, val directory: Boolean, val size: Long, val modified: Long)

  private val base = folder.address.path.trim('/').split('/')
  private val client = SMBClient(config)
  private val connection: Connection
  private val share: DiskShare

  init {
    var pending: Connection? = null
    try {
      val port = folder.address.port.takeIf { it > 0 } ?: SMBClient.DEFAULT_PORT
      connection = client.connect(folder.address.host.removeSurrounding("[", "]"), port)
      pending = connection
      val account = if (login.user.isEmpty()) AuthenticationContext.guest() else {
        val name = login.user.substringAfter('\\')
        val domain = login.user.substringBefore('\\', "")
        AuthenticationContext(name, login.password, domain)
      }
      val session = try { connection.authenticate(account) } catch (error: SMBApiException) {
        if (error.status == NtStatus.STATUS_ACCESS_DENIED) throw SmbFolderException(SmbFolderException.Reason.LOGIN)
        throw error
      }
      share = session.connectShare(base.first()) as? DiskShare ?: throw SmbFolderException(SmbFolderException.Reason.PATH)
    } catch (error: Exception) {
      runCatching { pending?.close(true) }
      runCatching { client.close() }
      throw SmbFolderException.from(error)
    } finally { login.password.fill('\u0000') }
  }

  fun entries(path: List<String>, visit: (Entry) -> Unit) {
    share.openDirectory(remotePath(path), setOf(AccessMask.FILE_LIST_DIRECTORY, AccessMask.FILE_READ_ATTRIBUTES),
      null, DIRECTORY_SHARING, SMB2CreateDisposition.FILE_OPEN, null).use { directory ->
      for (entry in directory) {
        val name = entry.fileName
        val attributes = entry.fileAttributes
        if (!NetworkFolders.validSegment(name) || attributes and FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.value != 0L) continue
        val child = attributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
        visit(Entry(name, child, entry.endOfFile, entry.changeTime.toEpochMillis()))
      }
    }
  }

  fun checkFolder() {
    try {
      share.openDirectory(remotePath(emptyList()), setOf(AccessMask.FILE_LIST_DIRECTORY, AccessMask.FILE_READ_ATTRIBUTES),
        null, DIRECTORY_SHARING, SMB2CreateDisposition.FILE_OPEN, null).use { }
    } catch (error: Exception) {
      throw SmbFolderException.from(error)
    }
  }

  fun image(path: List<String>): NetworkImageStream {
    val file = share.openFile(remotePath(path), setOf(AccessMask.FILE_READ_DATA, AccessMask.FILE_READ_ATTRIBUTES),
      null, setOf(SMB2ShareAccess.FILE_SHARE_READ), SMB2CreateDisposition.FILE_OPEN, null)
    val info = file.fileInformation
    val basic = info.basicInformation
    val size = info.standardInformation.endOfFile
    if (size <= 0) throw NetworkImageProtocolError()
    // The open handle denies write and delete sharing. A new handle must match before we retry.
    val identity = listOf(info.internalInformation.indexNumber, basic.creationTime.windowsTimeStamp,
      basic.lastWriteTime.windowsTimeStamp, basic.changeTime.windowsTimeStamp).joinToString(":")
    return object : NetworkImageStream {
      override val version = NetworkImageVersion(size, identity)
      override fun read(offset: Long, target: ByteArray) {
        try {
          var read = 0
          while (read < target.size) {
            val count = file.read(target, offset + read, read, target.size - read)
            if (count <= 0) throw EOFException("Incomplete SMB read")
            read += count
          }
        } catch (_: RuntimeException) {
          throw IOException("SMB read interrupted")
        }
      }

      override fun close() = this@SmbTree.close()
    }
  }

  private fun remotePath(path: List<String>) = (base.drop(1) + path).joinToString("\\")

  override fun close() {
    // Drop the transport first, so closing after an outage cannot wait on SMB close replies.
    runCatching { connection.close(true) }
    client.close()
  }

  companion object {
    private const val TIMEOUT_MS = 2_500
    private val DIRECTORY_SHARING = setOf(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE,
      SMB2ShareAccess.FILE_SHARE_DELETE)
    private val socketFactory = object : SocketFactory() {
      override fun createSocket() = Socket()
      override fun createSocket(host: String, port: Int) = connect(InetSocketAddress(host, port))
      override fun createSocket(host: InetAddress, port: Int) = connect(InetSocketAddress(host, port))
      override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int) =
        connect(InetSocketAddress(host, port), InetSocketAddress(local, localPort))
      override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int) =
        connect(InetSocketAddress(host, port), InetSocketAddress(local, localPort))

      private fun connect(address: InetSocketAddress, local: InetSocketAddress? = null): Socket {
        val socket = createSocket()
        try {
          local?.let(socket::bind)
          socket.connect(address, TIMEOUT_MS)
          return socket
        } catch (error: IOException) {
          runCatching { socket.close() }
          throw error
        }
      }
    }
    private val config = SmbConfig.builder()
      .withSocketFactory(socketFactory)
      .withDialects(SMB2Dialect.SMB_2_0_2, SMB2Dialect.SMB_2_1, SMB2Dialect.SMB_3_0,
        SMB2Dialect.SMB_3_0_2, SMB2Dialect.SMB_3_1_1)
      .withMultiProtocolNegotiate(false)
      .withDfsEnabled(false)
      .withAuthenticators(NtlmAuthenticator.Factory())
      .withSigningEnabled(true)
      .withEncryptData(true)
      .withTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
      .withReadBufferSize(256 * 1024)
      .build()
  }
}
