package com.rfandango.haku_x.ui.library

import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rfandango.haku_x.data.AppPrefs
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.data.DiscInfoCache
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.GameScanner
import com.rfandango.haku_x.data.LibraryCatalog
import com.rfandango.haku_x.data.NetworkDisc
import com.rfandango.haku_x.data.NetworkFolders
import com.rfandango.haku_x.data.Storage
import com.rfandango.haku_x.data.XboxDisc
import com.rfandango.haku_x.data.XisoConverter
import com.rfandango.haku_x.data.hdd.Dashboard
import com.rfandango.haku_x.data.hdd.HddStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** The dashboard's install from the library: done of total bytes, what it is at; finished, with error or not. */
data class DashboardInstall(
  val done: Long = 0,
  val total: Long = 1,
  val what: String = "",
  val finished: Boolean = false,
  val error: String? = null,
)

data class LibraryState(
  val hasLocalFolders: Boolean = false,
  val localFolderReady: Boolean = false,
  val networkFolders: Set<Uri> = emptySet(),
  /** Folder enumeration and disc metadata are refreshed in the background. */
  val loading: Boolean = false,
  /** While loading: the discs not read before (0 while the folder is listed), and how many are read. */
  val toRead: Int = 0,
  val read: Int = 0,
  /** By title: the disc's own, else the file's name. */
  val games: List<Game> = emptyList(),
  val unavailableGames: Set<Uri> = emptySet(),
  val unavailableFolders: Set<Uri> = emptySet(),
  val query: String = "",
  /** What the discs read so far say (ID, regions, icon), by the game's URI. */
  val info: Map<Uri, DiscInfo> = emptyMap(),
  /** The discs' icons, decoded (LibraryViewModel.loadIcons), by the game's URI. */
  val icons: Map<Uri, ImageBitmap> = emptyMap(),
  /** A conversion to XISO: asked, under way, or its outcome. */
  val conversion: Conversion? = null,
  /** The dashboard is on the hard disk's C: (Dashboard): its button starts it, else installs it. */
  val dashboard: Boolean = false,
  /** The dashboard's install from its zip: under way (done of total), or its outcome. */
  val dashboardInstall: DashboardInstall? = null,
) {
  /** null includes both sources for recent games, favorites and collections. */
  internal fun visibleGames(network: Boolean? = null): List<Game> {
    val candidates = if (network == null) games else games.filter { NetworkFolders.isNetwork(it.uri) == network }
    val shown = distinctTitles(onePerDisc(candidates))
    return if (query.isBlank()) shown else shown.filter { it.title.contains(query.trim(), ignoreCase = true) }
  }

  /**
   * One card per disc (its title ID and certificate version: one title's
   * discs, like Dead or Alive Ultimate's, share the ID): an XISO over a full
   * dump of the same disc, and among several, the first by file name. Images
   * not read yet (or without an ID) all show.
   */
  private fun onePerDisc(candidates: List<Game>): List<Game> {
    val chosen = candidates
      .filter { (info[it.uri]?.titleId ?: 0L) != 0L }
      .groupBy { Triple(info.getValue(it.uri).release, it.kind, it.folder.takeIf(NetworkFolders::isNetwork)) }
      .values
      .mapTo(HashSet()) { same ->
        val accessible = same.filter { it.uri !in unavailableGames }.ifEmpty { same }
        val xisos = accessible.filter { !info.getValue(it.uri).isFullDump }
        xisos.ifEmpty { accessible }.minBy { it.relativePath.substringAfterLast('/').lowercase(Locale.ROOT) }.uri
      }
    return candidates.filter { (info[it.uri]?.titleId ?: 0L) == 0L || it.uri in chosen }
  }

  /**
   * Cards that would share a title show their files' names instead: the
   * certificate names the title, not the disc (both of Dead or Alive
   * Ultimate's say DEAD OR ALIVE ULTIMATE). Without the brackets first; with
   * them when that still leaves two the same ("Halo (USA)", "Halo (Europe)").
   */
  private fun distinctTitles(shown: List<Game>): List<Game> {
    var out = shown
    for (brackets in listOf(false, true)) {
      val same = out.groupingBy { it.title.lowercase(Locale.ROOT) }.eachCount().filterValues { it > 1 }.keys
      if (same.isEmpty()) break
      out = out.map {
        if (it.title.lowercase(Locale.ROOT) in same) it.copy(title = GameScanner.fileTitle(it.relativePath, brackets, it.kind == com.rfandango.haku_x.data.GameKind.FOLDER)) else it
      }
    }
    return if (out === shown) shown else out.sortedBy { it.title.lowercase(Locale.ROOT) }
  }
}

data class Conversion(
  val game: Game,
  val phase: Phase,
  /** The XISO's file name. */
  val output: String,
  val done: Long = 0,
  val total: Long = 0,
  /** Done: whether the original went into XisoConverter.ORIGINALS_FOLDER. */
  val originalMoved: Boolean = true,
  /** Failed: why. */
  val error: String? = null,
) {
  enum class Phase { CONFIRM, RUNNING, DONE, FAILED }
}

class LibraryViewModel(app: Application) : AndroidViewModel(app) {
  internal val organization = com.rfandango.haku_x.data.LibraryOrganization(app)
  private val prefs = AppPrefs(app)
  private val discInfo = DiscInfoCache(app)
  private val catalog = LibraryCatalog(app)
  private val hddRoot = HddStore(app).root
  private var scanJob: Job? = null

  private val _state = MutableStateFlow(LibraryState())
  val state: StateFlow<LibraryState> = _state.asStateFlow()

  init {
    refresh()
  }

  /** Back on screen: the games folders may have changed in the settings, the dashboard come or gone (Hard disk). */
  fun onResume() {
    if (folders() != scannedFolders || _state.value.unavailableFolders.isNotEmpty() && !_state.value.loading) {
      refresh()
    }
    _state.update { it.copy(dashboard = Dashboard.installed(hddRoot)) }
  }

  /** The dashboard's files from the zip at uri onto C: (the library's dashboard button, none installed). */
  fun installDashboard(uri: Uri) {
    if (_state.value.dashboardInstall?.finished == false) return
    _state.update { it.copy(dashboardInstall = DashboardInstall()) }
    val app = getApplication<Application>()
    viewModelScope.launch {
      val r = withContext(Dispatchers.IO) {
        runCatching {
          Dashboard.install({ app.contentResolver.openInputStream(uri)!! }, hddRoot) { d, t, w ->
            _state.update { s -> s.copy(dashboardInstall = s.dashboardInstall?.copy(done = d, total = t, what = w)) }
          }
        }
      }
      _state.update {
        it.copy(
          dashboard = Dashboard.installed(hddRoot),
          dashboardInstall = it.dashboardInstall?.copy(
            finished = true,
            error = r.exceptionOrNull()?.let { e -> e.message ?: e.javaClass.simpleName },
          ),
        )
      }
    }
  }

  fun dismissDashboardInstall() {
    if (_state.value.dashboardInstall?.finished == true) _state.update { it.copy(dashboardInstall = null) }
  }

  private var scannedFolders: List<Uri> = emptyList()

  private fun folders() = prefs.gamesFolders + runCatching {
    NetworkFolders(getApplication<Application>()).list().map { it.root }
  }.getOrDefault(emptyList())

  fun refresh() {
    val folders = folders()
    val networkFolders = folders.filterTo(HashSet(), NetworkFolders::isNetwork)
    scannedFolders = folders
    val previous = scanJob
    previous?.cancel()
    _state.update { it.copy(loading = true, toRead = 0, read = 0,
      hasLocalFolders = folders.any { it !in networkFolders }, networkFolders = networkFolders) }
    scanJob = viewModelScope.launch {
      // An older SAF query may still be returning. Wait before writing the same catalog/cache.
      previous?.join()
      try {
        withContext(Dispatchers.IO) { scan(folders) }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        Log.w("hakuX-library", "Could not refresh game catalog", error)
      } finally {
        if (currentCoroutineContext().isActive) _state.update { it.copy(loading = false) }
      }
    }
  }

  private suspend fun scan(folders: List<Uri>) {
    val context = currentCoroutineContext()
    val app = getApplication<Application>()
    val previous = _state.value
    val originals = (catalog.read(folders.toSet()) + previous.games.filter { it.folder in folders })
      .associateByTo(LinkedHashMap()) { it.uri }
    val games = LinkedHashMap(originals)
    val info = HashMap(previous.info.filterKeys(games::containsKey))
    val icons = HashMap(previous.icons.filterKeys(games::containsKey))
    val offline = previous.unavailableGames.filterTo(HashSet(), games::containsKey)
    val unavailable = HashSet(previous.unavailableFolders.intersect(folders.toSet()))
    var localReady = previous.localFolderReady

    fun publish() {
      context.ensureActive()
      val titles = sorted(games.values.map { game -> info[game.uri]?.title?.let { game.copy(title = it) } ?: game })
      val discInfo = info.toMap()
      val covers = icons.toMap()
      val unavailableGames = offline.toSet()
      val unavailableFolders = unavailable.toSet()
      _state.update { it.copy(games = titles, info = discInfo, icons = covers, localFolderReady = localReady,
        unavailableGames = unavailableGames, unavailableFolders = unavailableFolders) }
    }

    // Render the last library immediately; cached disc IDs fill in without opening any image.
    publish()
    for (game in games.values) {
      context.ensureActive()
      if (game.uri !in info) discInfo.cached(game)?.let { info[game.uri] = it }
    }
    icons.putAll(loadIcons(info.filterKeys { it !in icons }))
    publish()
    val readable = folders.filter { folder ->
      context.ensureActive()
      NetworkFolders.isNetwork(folder) || runCatching { Storage.isFolderReady(app, folder) }.getOrDefault(false)
    }
    localReady = readable.any { !NetworkFolders.isNetwork(it) }
    unavailable.clear()
    unavailable.addAll(folders - readable.toSet())
    offline.clear()
    games.values.filter { it.folder in unavailable }.forEach { offline.add(it.uri) }
    publish()

    val started = SystemClock.elapsedRealtime()
    val found = GameScanner.scanCatalog(app, readable, context::ensureActive) { batch ->
      for (game in batch) {
        val old = games.put(game.uri, game)
        offline.remove(game.uri)
        if (old == null || old.sizeBytes != game.sizeBytes || old.modified != game.modified) {
          info.remove(game.uri)
          icons.remove(game.uri)
          discInfo.cached(game)?.let { read ->
            info[game.uri] = read
            icons.putAll(loadIcons(mapOf(game.uri to read)))
          }
        }
      }
      publish()
    }
    unavailable.addAll(found.incompleteFolders)
    localReady = readable.any { !NetworkFolders.isNetwork(it) && it !in unavailable }
    val seen = found.games.mapTo(HashSet()) { it.uri }
    games.entries.removeAll { (uri, game) -> uri !in seen && game.folder !in unavailable }
    games.values.filter {
      it.uri !in seen || NetworkFolders.isNetwork(it.uri) && it.folder in unavailable
    }.forEach { offline.add(it.uri) }
    info.keys.retainAll(games.keys)
    icons.keys.retainAll(games.keys)
    publish()
    Log.i("hakuX-library", "scan: ${found.games.size} games in ${readable.size} folders, ${SystemClock.elapsedRealtime() - started} ms")
    val pending = found.games.filter { it.uri !in info && it.uri !in offline }
    val checkedSources = HashSet<Uri>()
    _state.update { it.copy(toRead = pending.size) }
    for ((index, game) in pending.withIndex()) {
      context.ensureActive()
      val read = if (game.folder in unavailable) null else runCatching { discInfo.read(game) }.getOrNull()
      if (read != null) {
        info[game.uri] = read
        icons.putAll(loadIcons(mapOf(game.uri to read)))
        checkedSources.remove(game.folder)
      } else if (NetworkFolders.isNetwork(game.uri) && game.folder !in unavailable &&
        checkedSources.add(game.folder) && !NetworkDisc.available(app, game.folder)) {
        unavailable.add(game.folder)
        games.values.filter { it.folder == game.folder }.forEach { offline.add(it.uri) }
      }
      publish()
      _state.update { it.copy(read = index + 1) }
    }
    context.ensureActive()
    runCatching { catalog.write(_state.value.games) }
      .onFailure { Log.w("hakuX-library", "Could not store game catalog", it) }
    if (unavailable.isEmpty() && games.isNotEmpty()) discInfo.retainOnly(games.values.toList())
  }

  /** Resolve the chosen game without waiting behind the rest of the metadata scan. */
  internal suspend fun resolveDisc(game: Game): DiscInfo? = _state.value.info[game.uri] ?: withContext(Dispatchers.IO) {
    val app = getApplication<Application>()
    discInfo.cached(game) ?: XboxDisc.open(app, game.uri) {
      DiscInfo(it.titleName, it.titleId, it.version, it.regions, it.partitionOffset, null)
    }
  }?.also { info -> _state.update { current ->
    if (current.games.any { it.uri == game.uri } && game.uri !in current.info) current.copy(info = current.info + (game.uri to info))
    else current
  } }

  @Volatile private var cancelConversion = false

  /** Asks to convert a full dump to an XISO (the long press menu). */
  fun askConvert(game: Game) = _state.update {
    val name = XisoConverter.outputName(game.relativePath.substringAfterLast('/'))
    it.copy(conversion = Conversion(game, Conversion.Phase.CONFIRM, name))
  }

  /** Closes the conversion dialog (not while one runs: that's cancelConversion). */
  fun dismissConversion() = _state.update {
    if (it.conversion?.phase == Conversion.Phase.RUNNING) it else it.copy(conversion = null)
  }

  fun cancelConversion() {
    cancelConversion = true
  }

  /**
   * Converts the asked game. The XISO inherits the dump's disc info (the
   * cache entry moves to it), then the folder is listed again.
   */
  fun startConversion() {
    val c = _state.value.conversion?.takeIf { it.phase == Conversion.Phase.CONFIRM } ?: return
    val folder = c.game.folder
    val app = getApplication<Application>()
    val info = _state.value.info[c.game.uri]
    cancelConversion = false
    _state.update { it.copy(conversion = c.copy(phase = Conversion.Phase.RUNNING)) }
    viewModelScope.launch {
      val result = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        var shown = 0L
        XisoConverter.convert(
          app, folder, c.game,
          progress = { done, total ->
            val now = SystemClock.uptimeMillis()
            if (now - shown >= 250 || done == total) {
              shown = now
              _state.update { s -> s.copy(conversion = s.conversion?.copy(done = done, total = total)) }
            }
          },
          cancelled = { cancelConversion || !context.isActive },
        )
      }
      when (result) {
        is XisoConverter.Result.Done -> {
          if (info != null) {
            withContext(Dispatchers.IO) {
              val dir = c.game.relativePath.substringBeforeLast('/', "")
              val path = if (dir.isEmpty()) c.output else "$dir/${c.output}"
              discInfo.converted(c.game, info, Game(c.game.title, result.xiso.uri, path, result.xiso.length(), folder))
            }
          }
          _state.update {
            it.copy(conversion = c.copy(phase = Conversion.Phase.DONE, originalMoved = result.originalMoved))
          }
          refresh()
        }
        is XisoConverter.Result.Failed ->
          _state.update { it.copy(conversion = c.copy(phase = Conversion.Phase.FAILED, error = result.message)) }
        XisoConverter.Result.Cancelled -> _state.update { it.copy(conversion = null) }
      }
    }
  }

  fun setQuery(query: String) = _state.update { it.copy(query = query) }

  private fun sorted(games: List<Game>) = games.sortedBy { it.title.lowercase(Locale.ROOT) }

  /**
   * The disc icons (small PNGs in the disc info cache), decoded once off the
   * main thread and uploaded ahead of drawing. A card that scrolls in then
   * draws a bitmap it already has: an image request per card, set up on the
   * main thread as each one composed, was part of what made fast scrolls
   * stutter. Blocking.
   */
  private fun loadIcons(info: Map<Uri, DiscInfo>): Map<Uri, ImageBitmap> {
    val icons = HashMap<Uri, ImageBitmap>()
    for ((uri, disc) in info) {
      val bitmap = disc.icon?.let { BitmapFactory.decodeFile(it.path) } ?: continue
      bitmap.prepareToDraw()
      icons[uri] = bitmap.asImageBitmap()
    }
    return icons
  }
}
