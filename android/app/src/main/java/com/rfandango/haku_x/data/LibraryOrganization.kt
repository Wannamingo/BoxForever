package com.rfandango.haku_x.data

import android.content.Context
import androidx.core.content.edit
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Membership belongs to an Xbox title and revision, independently of the library scan. */
internal class LibraryOrganization(context: Context) {
  data class Collection(val id: String, val name: String, val titles: Set<String> = emptySet())
  data class State(val favorites: Set<String> = emptySet(), val collections: List<Collection> = emptyList()) {
    fun nameAvailable(name: String, except: String? = null): Boolean = validName(name.trim()) &&
      collections.none { it.id != except && it.name.equals(name.trim(), ignoreCase = true) }
  }

  private val prefs = context.getSharedPreferences("library_organization", Context.MODE_PRIVATE)
  private val current = MutableStateFlow(runCatching { decode(prefs.getString("data", "{}").orEmpty()) }.getOrDefault(State()))
  val state = current.asStateFlow()

  fun toggleFavorite(key: String) = update { it.copy(favorites = it.favorites.toggle(key)) }

  fun create(name: String, member: String? = null): String? {
    val id = UUID.randomUUID().toString()
    update { state ->
      if (state.nameAvailable(name)) state.copy(collections = state.collections + Collection(id, name.trim(), setOfNotNull(member)))
      else state
    }
    return id.takeIf { current.value.collections.any { collection -> collection.id == id } }
  }

  fun rename(id: String, name: String) = update { state ->
    if (state.nameAvailable(name, id)) state.copy(collections = state.collections.map {
      if (it.id == id) it.copy(name = name.trim()) else it
    }) else state
  }

  fun delete(id: String) = update { state -> state.copy(collections = state.collections.filterNot { it.id == id }) }

  fun toggleMembership(id: String, key: String) = update { state -> state.copy(collections = state.collections.map {
    if (it.id == id) it.copy(titles = it.titles.toggle(key)) else it
  }) }

  @Synchronized
  private fun update(apply: (State) -> State) {
    val next = apply(current.value)
    if (next != current.value) {
      prefs.edit { putString("data", encode(next)) }
      current.value = next
    }
  }

  companion object {
    fun key(disc: DiscInfo?): String? = disc?.takeIf { it.titleId != 0L }?.let {
      GameOverrides.gameKey(it.titleId, it.version, null)
    }

    private fun validName(name: String) = name.length in 1..60 && name.none(Char::isISOControl)
    private fun Set<String>.toggle(key: String) = if (key in this) this - key else this + key

    internal fun encode(state: State) = JSONObject().put("favorites", JSONArray(state.favorites.sorted()))
      .put("collections", JSONArray(state.collections.map {
        JSONObject().put("id", it.id).put("name", it.name).put("titles", JSONArray(it.titles.sorted()))
      })).toString()

    internal fun decode(text: String): State {
      val json = JSONObject(text)
      val groups = json.optJSONArray("collections") ?: JSONArray()
      return State(keys(json.optJSONArray("favorites")), (0 until groups.length()).mapNotNull { index ->
        val group = groups.optJSONObject(index) ?: return@mapNotNull null
        val id = group.optString("id")
        val name = group.optString("name").trim()
        if (id.isEmpty() || !validName(name)) null else Collection(id, name, keys(group.optJSONArray("titles")))
      }.distinctBy(Collection::id))
    }

    private fun keys(values: JSONArray?): Set<String> = if (values == null) emptySet() else
      (0 until values.length()).map { values.optString(it).uppercase(Locale.ROOT) }.filter(SlotArchive.gameKey::matches).toSet()
  }
}
