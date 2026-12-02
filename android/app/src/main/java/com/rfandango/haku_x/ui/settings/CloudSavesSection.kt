package com.rfandango.haku_x.ui.settings

import android.accounts.AccountManager
import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.CloudDrive
import com.rfandango.haku_x.data.CloudSaves
import com.rfandango.haku_x.data.DriveDirectory
import com.rfandango.haku_x.data.DriveSignInRequired
import com.rfandango.haku_x.data.GoogleDriveFolder
import com.rfandango.haku_x.data.YandexDriveFolder
import com.rfandango.haku_x.data.validSegment
import com.rfandango.haku_x.ui.common.Hint
import com.rfandango.haku_x.ui.common.Section
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.yandex.authsdk.YandexAuthLoginOptions
import com.yandex.authsdk.YandexAuthOptions
import com.yandex.authsdk.YandexAuthResult
import com.yandex.authsdk.YandexAuthSdk
import com.yandex.authsdk.internal.strategy.LoginType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class DriveSelection(val provider: CloudDrive, val token: String, val expiresAt: Long,
  val directories: List<DriveDirectory>, val path: String? = null,
  val googlePath: List<DriveDirectory> = emptyList(), val googleEmail: String? = null)

private val CloudDrive.where: Int
  get() = when (this) {
    CloudDrive.GOOGLE -> R.string.state_cloud_google
    CloudDrive.YANDEX -> R.string.state_cloud_yandex
  }

@Composable
private fun DrivePath(path: String, provider: String? = null) {
  Surface(
    modifier = Modifier.fillMaxWidth(),
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.primaryContainer,
    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
  ) {
    Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
      verticalAlignment = Alignment.CenterVertically) {
      if (provider != null) Icon(Icons.Filled.CheckCircle, contentDescription = null)
      Column {
        if (provider != null) Text(provider, style = MaterialTheme.typography.titleSmall)
        Text(path, style = MaterialTheme.typography.bodyMedium)
      }
    }
  }
}

@Composable
private fun DriveAction(
  label: String,
  enabled: Boolean,
  onClick: () -> Unit,
  icon: ImageVector? = null,
  opensPage: Boolean = true,
) {
  Surface(
    onClick = onClick,
    modifier = Modifier.fillMaxWidth(),
    enabled = enabled,
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor = if (enabled) MaterialTheme.colorScheme.onSurface
      else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
  ) {
    Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
      icon?.let { Icon(it, contentDescription = null) }
      Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
      if (opensPage) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
    }
  }
}

@Composable
internal fun CloudSavesSection() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var folder by remember { mutableStateOf(CloudSaves.folder(context)) }
  var webDav by remember { mutableStateOf(CloudSaves.webDav(context)) }
  var drive by remember { mutableStateOf(CloudSaves.drive(context)) }
  var selection by remember { mutableStateOf<DriveSelection?>(null) }
  var creatingFolder by remember { mutableStateOf(false) }
  var folderName by remember { mutableStateOf("") }
  var folderCreateFailed by remember { mutableStateOf(false) }
  var editWebDav by remember { mutableStateOf(false) }
  var catalog by remember { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }
  var syncing by remember { mutableStateOf(false) }
  var message by remember { mutableStateOf<String?>(null) }
  val name by produceState<String?>(null, folder) {
    value = folder?.let { uri ->
      withContext(Dispatchers.IO) {
        runCatching { androidx.documentfile.provider.DocumentFile.fromTreeUri(context, uri)?.name }.getOrNull()
      }
    }
  }

  fun sync() {
    if (busy || syncing) return
    syncing = true
    scope.launch {
      val result = withContext(Dispatchers.IO) { runCatching { CloudSaves.sync(context) } }
      message = result.fold({ if (it.inProgress) context.getString(R.string.state_cloud_sync_in_progress)
        else context.getString(R.string.state_cloud_result, it.uploaded, it.downloaded, it.conflicts, it.errors) },
        { context.getString(if (it is DriveSignInRequired) R.string.state_cloud_sign_in_again else R.string.state_cloud_unavailable) })
      syncing = false
    }
  }

  fun openDirectory(provider: CloudDrive, token: String, expiresAt: Long, path: String?,
    googlePath: List<DriveDirectory> = emptyList(), googleEmail: String? = null): DriveSelection =
    when (provider) {
      CloudDrive.GOOGLE -> {
        val disk = GoogleDriveFolder(token, googlePath.lastOrNull()?.id ?: GoogleDriveFolder.ROOT)
        DriveSelection(provider, token, expiresAt, disk.directories().sortedBy { it.name.lowercase() },
          googlePath = googlePath, googleEmail = googleEmail ?: disk.account().getString("emailAddress"))
      }
      CloudDrive.YANDEX -> {
        val disk = YandexDriveFolder(token, path ?: YandexDriveFolder(token).preferredRoot())
        DriveSelection(provider, token, expiresAt, disk.directories().sortedBy { it.name.lowercase() }, disk.path)
      }
    }

  fun chooseDirectory(provider: CloudDrive, token: String, expiresAt: Long = 0L, path: String? = null,
    googlePath: List<DriveDirectory> = emptyList(), googleEmail: String? = null) {
    busy = true
    message = null
    scope.launch {
      val folders = withContext(Dispatchers.IO) {
        runCatching { openDirectory(provider, token, expiresAt, path, googlePath, googleEmail) }
      }
      busy = false
      folders.onSuccess { selection = it }
        .onFailure { message = context.getString(R.string.state_cloud_unavailable) }
    }
  }

  fun connectDrive(pick: DriveSelection, directory: DriveDirectory?) {
    busy = true
    scope.launch {
      val connected = withContext(Dispatchers.IO) {
        runCatching {
          val chosen = directory ?: when (pick.provider) {
            CloudDrive.GOOGLE -> GoogleDriveFolder(pick.token).createDirectory()
            CloudDrive.YANDEX -> YandexDriveFolder(pick.token, checkNotNull(pick.path)).createDirectory()
          }
          CloudSaves.connectDrive(context, pick.provider, pick.token, chosen, pick.expiresAt)
        }
      }
      busy = false
      selection = null
      connected.onSuccess {
        drive = it
        folder = null
        webDav = null
        sync()
      }.onFailure { message = context.getString(R.string.state_cloud_unavailable) }
    }
  }

  fun googleAuthorized(result: AuthorizationResult) {
    val token = result.accessToken
    if (token.isNullOrBlank() || GoogleDriveFolder.SCOPE !in result.grantedScopes) {
      busy = false
      message = context.getString(R.string.state_cloud_google_access_denied)
    } else chooseDirectory(CloudDrive.GOOGLE, token)
  }

  fun googleFailure(error: Throwable) {
    val status = (error as? ApiException)?.statusCode
    android.util.Log.w("hakuX-cloud-saves",
      "Google Drive authorization failed (status ${status ?: error.javaClass.simpleName})")
    busy = false
    message = context.getString(when (status) {
      CommonStatusCodes.NETWORK_ERROR -> R.string.state_cloud_unavailable
      CommonStatusCodes.CANCELED -> R.string.state_cloud_google_cancelled
      else -> R.string.state_cloud_google_access_denied
    })
  }

  val google = remember(context) { Identity.getAuthorizationClient(context) }
  val googleConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
    busy = false
    if (result.resultCode == Activity.RESULT_OK || result.data != null) {
      runCatching { google.getAuthorizationResultFromIntent(result.data) }
        .onSuccess(::googleAuthorized).onFailure(::googleFailure)
    } else message = context.getString(R.string.state_cloud_google_cancelled)
  }
  fun googleFolderAuthorized(result: AuthorizationResult) {
    val token = result.accessToken
    val id = result.tokenResponseParams?.getString("picked_file_ids")?.split(',')?.singleOrNull()?.trim()
    if (token.isNullOrBlank() || GoogleDriveFolder.SCOPE !in result.grantedScopes || id.isNullOrBlank()) {
      busy = false
      message = context.getString(R.string.state_cloud_google_folder_unavailable)
      return
    }
    scope.launch {
      val opened = withContext(Dispatchers.IO) {
        runCatching {
          val picked = GoogleDriveFolder(token).writableDirectory(id)
          openDirectory(CloudDrive.GOOGLE, token, 0, null, googlePath = listOf(picked))
        }
      }
      busy = false
      opened.onSuccess { selection = it }.onFailure {
        message = context.getString(R.string.state_cloud_google_folder_unavailable)
      }
    }
  }
  val googleFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
    busy = false
    if (result.resultCode == Activity.RESULT_OK || result.data != null) {
      busy = true
      runCatching { google.getAuthorizationResultFromIntent(result.data) }
        .onSuccess(::googleFolderAuthorized).onFailure(::googleFailure)
    } else message = context.getString(R.string.state_cloud_google_cancelled)
  }
  fun pickGoogleFolder(account: String) {
    busy = true
    message = null
    google.authorize(CloudSaves.googleRequest(account, pickFolder = true)).addOnSuccessListener { authorization ->
      val intent = authorization.pendingIntent
      if (intent != null) {
        runCatching { googleFolderPicker.launch(IntentSenderRequest.Builder(intent).build()) }.onFailure(::googleFailure)
      } else googleFolderAuthorized(authorization)
    }.addOnFailureListener(::googleFailure)
  }
  val googleAccount = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
    val account = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
    if (result.resultCode != Activity.RESULT_OK || account.isNullOrBlank()) {
      busy = false
      message = context.getString(if (result.resultCode != Activity.RESULT_OK) R.string.state_cloud_google_cancelled
        else R.string.state_cloud_google_access_denied)
    } else {
      google.authorize(CloudSaves.googleRequest(account)).addOnSuccessListener { authorization ->
        val intent = authorization.pendingIntent
        if (intent != null) {
          runCatching { googleConsent.launch(IntentSenderRequest.Builder(intent).build()) }.onFailure(::googleFailure)
        } else googleAuthorized(authorization)
      }.addOnFailureListener(::googleFailure)
    }
  }
  val yandex = remember(context) { YandexAuthSdk.create(YandexAuthOptions(context.applicationContext)) }
  val yandexSignIn = rememberLauncherForActivityResult(yandex.contract) { result ->
    busy = false
    when (result) {
      is YandexAuthResult.Success -> {
        val expiresAt = result.token.expiresIn.takeIf { it in 1..315_576_000L }
          ?.let { System.currentTimeMillis() + it * 1000 } ?: 0L
        chooseDirectory(CloudDrive.YANDEX, result.token.value, expiresAt)
      }
      is YandexAuthResult.Failure -> message = context.getString(R.string.state_cloud_sign_in_again)
      YandexAuthResult.Cancelled -> Unit
    }
  }

  val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
    if (uri != null) runCatching { CloudSaves.connect(context, uri) }.onSuccess {
      folder = uri
      webDav = null
      drive = null
      sync()
    }.onFailure { message = context.getString(R.string.state_cloud_unavailable) }
  }
  Section(stringResource(R.string.state_cloud_title))
  Hint(stringResource(R.string.state_cloud_hint))
  if (folder != null) Text(name ?: stringResource(R.string.state_cloud_connected))
  webDav?.let { Text(it.address) }
  drive?.let {
    val folderLabel = if (it.provider == CloudDrive.YANDEX) {
      it.directory.id.removePrefix("app:").removePrefix("disk:").let { path ->
        if (path.startsWith('/')) path else "/$path"
      }
    } else it.directory.name
    DrivePath(folderLabel, stringResource(it.provider.where))
  }
  Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    drive?.let { connected ->
      DriveAction(stringResource(if (connected.provider == CloudDrive.GOOGLE)
        R.string.state_cloud_google_change_folder else R.string.state_cloud_yandex_change_folder), enabled = !busy, onClick = {
        busy = true
        message = null
        scope.launch {
          val result = withContext(Dispatchers.IO) {
            runCatching {
              when (connected.provider) {
                CloudDrive.GOOGLE -> {
                  val session = CloudSaves.googleSession(context)
                  openDirectory(connected.provider, session.token, 0, null, googleEmail = session.email)
                }
                CloudDrive.YANDEX -> {
                  val session = CloudSaves.yandexSession(context)
                  openDirectory(connected.provider, session.token, session.expiresAt, null)
                }
              }
            }
          }
          busy = false
          result.onSuccess { selection = it }.onFailure {
            message = context.getString(if (it is DriveSignInRequired) R.string.state_cloud_sign_in_again
              else R.string.state_cloud_unavailable)
          }
        }
      })
    }
    if (drive != null || webDav != null || folder != null) {
      DriveAction(stringResource(R.string.cloud_versions_title), enabled = !busy, onClick = { catalog = true })
    }
    if (drive?.provider == CloudDrive.YANDEX) {
      TextButton(enabled = !busy, onClick = {
        busy = true
        message = null
        scope.launch {
          val result = withContext(Dispatchers.IO) { runCatching { CloudSaves.verifyYandexConnection(context) } }
          busy = false
          message = context.getString(when {
            result.isSuccess -> R.string.state_cloud_connection_ok
            result.exceptionOrNull() is DriveSignInRequired -> R.string.state_cloud_sign_in_again
            else -> R.string.state_cloud_connection_failed
          })
        }
      }) { Text(stringResource(R.string.state_cloud_connection_test)) }
    }
    DriveAction(stringResource(R.string.state_cloud_google_connect), enabled = !busy, onClick = {
      message = null
      val availability = GoogleApiAvailability.getInstance()
      val status = availability.isGooglePlayServicesAvailable(context)
      if (status != ConnectionResult.SUCCESS) {
        android.util.Log.w("hakuX-cloud-saves", "Google Play services unavailable: ${availability.getErrorString(status)} ($status)")
        message = context.getString(R.string.state_cloud_google_services)
      } else {
        busy = true
        runCatching {
          googleAccount.launch(AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), null, null, null, null))
        }.onFailure {
          busy = false
          message = context.getString(R.string.state_cloud_sign_in_again)
        }
      }
    })
    DriveAction(stringResource(R.string.state_cloud_yandex_connect), enabled = !busy, onClick = {
      busy = true
      message = null
      runCatching {
        yandexSignIn.launch(YandexAuthLoginOptions(LoginType.CHROME_TAB))
      }.onFailure {
        busy = false
        message = context.getString(R.string.state_cloud_sign_in_again)
      }
    })
  }
  TextButton(enabled = !busy, onClick = { editWebDav = true }) { Text(stringResource(R.string.state_cloud_webdav)) }
  TextButton(enabled = !busy, onClick = { pick.launch(folder) }) { Text(stringResource(R.string.state_cloud_folder)) }
  if (folder != null || webDav != null || drive != null) Row {
    Button(enabled = !busy && !syncing, onClick = ::sync) {
      Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
      Text(stringResource(R.string.state_cloud_sync))
    }
    TextButton(enabled = !busy, onClick = {
      runCatching { CloudSaves.connect(context, null) }.onSuccess {
        folder = null
        webDav = null
        drive = null
        message = null
      }.onFailure { message = context.getString(R.string.state_cloud_unavailable) }
    }) { Text(stringResource(R.string.state_cloud_disconnect)) }
  }
  if (busy || syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
  if (syncing) Text(stringResource(R.string.state_cloud_sync_in_progress))
  message?.let { Text(it) }
  if (catalog) CloudSaveCatalogDialog(onDismiss = { catalog = false })
  selection?.let { pick ->
    val path = pick.path
    val googleRoot = stringResource(R.string.state_cloud_google_root)
    val googleParent = pick.googlePath.lastOrNull() ?: DriveDirectory(GoogleDriveFolder.ROOT, googleRoot)
    val shownPath = path?.substringAfter(':') ?:
      (listOf(googleRoot) + pick.googlePath.map { it.name }).joinToString(" / ")
    if (creatingFolder) AlertDialog(
      onDismissRequest = { if (!busy) creatingFolder = false },
      title = { Text(stringResource(R.string.state_cloud_new_folder)) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
          DrivePath(shownPath)
          OutlinedTextField(folderName, { folderName = it }, Modifier.fillMaxWidth(),
            enabled = !busy, singleLine = true, isError = folderCreateFailed,
            label = { Text(stringResource(R.string.state_cloud_new_folder_name)) })
          if (folderCreateFailed) Text(stringResource(R.string.state_cloud_unavailable),
            color = MaterialTheme.colorScheme.error)
          if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
      },
      confirmButton = {
        Button(enabled = !busy && validSegment(folderName.trim()), onClick = {
          busy = true
          folderCreateFailed = false
          val nameToCreate = folderName.trim()
          scope.launch {
            val result = withContext(Dispatchers.IO) {
              runCatching {
                when (pick.provider) {
                  CloudDrive.GOOGLE -> {
                    val created = GoogleDriveFolder(pick.token, googleParent.id).createDirectory(nameToCreate)
                    openDirectory(pick.provider, pick.token, 0, null, pick.googlePath + created, pick.googleEmail)
                  }
                  CloudDrive.YANDEX -> {
                    val created = YandexDriveFolder(pick.token, checkNotNull(path)).createDirectory(nameToCreate)
                    openDirectory(pick.provider, pick.token, pick.expiresAt, created.id)
                  }
                }
              }
            }
            busy = false
            result.onSuccess {
              selection = it
              creatingFolder = false
            }.onFailure { folderCreateFailed = true }
          }
        }) { Text(stringResource(R.string.state_cloud_create_folder)) }
      },
      dismissButton = {
        TextButton(enabled = !busy, onClick = { creatingFolder = false }) {
          Text(stringResource(android.R.string.cancel))
        }
      },
    ) else AlertDialog(
      onDismissRequest = { if (!busy) selection = null },
      title = { Text(stringResource(pick.provider.where)) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          DrivePath(shownPath)
          key(path, pick.googlePath) {
            Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
              verticalArrangement = Arrangement.spacedBy(6.dp)) {
              Hint(stringResource(when {
                path == null -> R.string.state_cloud_google_folders
                path.startsWith("disk:/") -> R.string.state_cloud_yandex_folders
                else -> R.string.state_cloud_yandex_app_only
              }))
              if (pick.googlePath.isNotEmpty() || (path != null && path.substringAfter(':') != "/")) {
                DriveAction(stringResource(R.string.state_cloud_parent_folder), enabled = !busy,
                  icon = Icons.AutoMirrored.Filled.ArrowBack, opensPage = false, onClick = {
                    if (path == null) chooseDirectory(pick.provider, pick.token,
                      googlePath = pick.googlePath.dropLast(1), googleEmail = pick.googleEmail)
                    else {
                      val parent = path.substringBeforeLast('/') + if (path.count { it == '/' } == 1) "/" else ""
                      chooseDirectory(pick.provider, pick.token, pick.expiresAt, parent)
                    }
                  })
              }
              DriveAction(stringResource(R.string.state_cloud_new_folder), enabled = !busy,
                icon = Icons.Filled.Add, opensPage = false, onClick = {
                  folderName = ""
                  folderCreateFailed = false
                  creatingFolder = true
                })
              pick.googleEmail?.let { account ->
                DriveAction(stringResource(R.string.state_cloud_google_pick_existing), enabled = !busy,
                  onClick = { pickGoogleFolder(account) })
              }
              for (directory in pick.directories) {
                DriveAction(directory.name, enabled = !busy, onClick = {
                  if (path == null) chooseDirectory(pick.provider, pick.token,
                    googlePath = pick.googlePath + directory, googleEmail = pick.googleEmail)
                  else chooseDirectory(pick.provider, pick.token, pick.expiresAt, directory.id)
                })
              }
              TextButton(enabled = !busy, onClick = { connectDrive(pick, null) }) {
                Text(stringResource(if (path?.startsWith("disk:/") == true)
                  R.string.state_cloud_yandex_root_default else R.string.state_cloud_default_folder))
              }
            }
          }
          if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
          message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
      },
      confirmButton = {
        Button(enabled = !busy, onClick = {
          val current = if (path == null) googleParent else DriveDirectory(path, path.substringAfterLast('/').ifEmpty { "/" })
          connectDrive(pick, current)
        }) { Text(stringResource(R.string.state_cloud_use_current_folder)) }
      },
      dismissButton = {
        TextButton(enabled = !busy, onClick = { selection = null }) { Text(stringResource(android.R.string.cancel)) }
      },
    )
  }
  if (editWebDav) {
    val focus = LocalFocusManager.current
    val nextField = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Next) })
    var address by remember { mutableStateOf(webDav?.address.orEmpty()) }
    var username by remember { mutableStateOf(webDav?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
      onDismissRequest = { if (!busy) editWebDav = false },
      title = { Text(stringResource(R.string.state_cloud_webdav)) },
      text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Hint(stringResource(R.string.state_cloud_webdav_hint))
          OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
            label = { Text(stringResource(R.string.state_cloud_webdav_address)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            keyboardActions = nextField)
          OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
            label = { Text(stringResource(R.string.state_cloud_webdav_user)) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), keyboardActions = nextField)
          OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
            label = { Text(stringResource(R.string.state_cloud_webdav_password)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done))
          if (busy) LinearProgressIndicator()
          if (failed) Text(stringResource(R.string.state_cloud_webdav_error))
        }
      },
      confirmButton = {
        TextButton(enabled = !busy && address.isNotBlank() && username.isNotBlank() && password.isNotEmpty(), onClick = {
          failed = false
          busy = true
          scope.launch {
            val result = withContext(Dispatchers.IO) {
              runCatching { CloudSaves.connectWebDav(context, address, username.trim(), password) }
            }
            busy = false
            result.onSuccess {
              folder = null
              webDav = it
              drive = null
              editWebDav = false
              sync()
            }.onFailure { failed = true }
          }
        }) { Text(stringResource(R.string.state_cloud_webdav_connect)) }
      },
      dismissButton = {
        TextButton(enabled = !busy, onClick = { editWebDav = false }) {
          Text(stringResource(android.R.string.cancel))
        }
      }
    )
  }
}
