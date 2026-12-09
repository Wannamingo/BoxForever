package com.rfandango.haku_x.data

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/** Selection records join the branches while leaving every original save available for recovery. */
internal object CloudSlotHistory {
  private val hash = Regex("[0-9a-f]{64}")
  internal const val recordLimit = 20 * 1024L
  private const val parentLimit = 128

  data class Node(val id: String, val state: String, val parents: Set<String>)

  class Graph(private val versions: List<Node>, private val choices: List<Node> = emptyList()) {
    private val states = versions.mapTo(mutableSetOf()) { it.state }
    private val nodes = (versions + choices).groupBy(Node::id).mapValues { (id, copies) ->
      copies.first().copy(parents = copies.flatMapTo(mutableSetOf()) { it.parents } - id)
    }
    val heads: List<Node> = run {
      val used = nodes.values.flatMapTo(mutableSetOf()) { it.parents }
      nodes.values.filter { it.id !in used }.sortedBy { it.id }
    }
    val incomplete = heads.any { it.state !in states }
    val latest get() = heads.firstOrNull()?.takeIf { candidate -> !incomplete && heads.all { it.state == candidate.state } }
    val hasHistory get() = nodes.isNotEmpty()
    fun baseState(id: String): String = nodes[id]?.state ?: id
    fun hasState(sha: String) = sha in states
    fun hasNode(id: String) = id in nodes
    fun withVersion(node: Node) = Graph(versions + node, choices)
    fun headIds() = heads.mapTo(sortedSetOf()) { it.id }
  }

  enum class Sync { IDLE, ACKNOWLEDGE, UPLOAD, DOWNLOAD, CONFLICT }

  fun next(graph: Graph, local: String?, base: String): Sync {
    val latest = graph.latest
    val baseState = graph.baseState(base)
    return when {
      latest == null && graph.hasHistory -> Sync.CONFLICT
      local == null && base.isNotEmpty() -> Sync.IDLE
      local != null && local == latest?.state -> Sync.ACKNOWLEDGE
      latest != null && (local == null || local == baseState) -> Sync.DOWNLOAD
      local == null -> Sync.IDLE
      graph.hasState(local) -> Sync.CONFLICT
      latest == null || latest.id == base || latest.state == baseState -> Sync.UPLOAD
      else -> Sync.CONFLICT
    }
  }

  fun encode(key: String, selected: String, parents: Set<String>): ByteArray {
    require(SlotArchive.gameKey.matches(key) && hash.matches(selected) && parents.size in 1..parentLimit && parents.all(hash::matches))
    return JSONObject().put("game", key).put("selected", selected)
      .put("parents", JSONArray(parents.sorted())).toString().toByteArray(Charsets.UTF_8)
  }

  fun id(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(Locale.ROOT, it) }

  fun decode(key: String, id: String, bytes: ByteArray): Node {
    require(bytes.size.toLong() in 1..recordLimit && id(bytes) == id)
    val json = JSONObject(bytes.toString(Charsets.UTF_8))
    val array = json.getJSONArray("parents")
    require(array.length() in 1..parentLimit)
    val parents = (0 until array.length()).mapTo(mutableSetOf()) { array.getString(it) }
    val selected = json.getString("selected")
    require(json.getString("game") == key && id !in parents && array.length() == parents.size &&
      hash.matches(selected) && parents.all(hash::matches))
    return Node(id, selected, parents)
  }

  fun freeManualSlot(isOccupied: (Int) -> Boolean): Int? = (2..SaveStateStore.SLOTS).firstOrNull { !isOccupied(it) }
}
