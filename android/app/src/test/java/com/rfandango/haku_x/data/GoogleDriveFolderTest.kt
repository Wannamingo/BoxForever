package com.rfandango.haku_x.data

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleDriveFolderTest {
  private val gameKey = "4541005B.2"
  private val gameName = "Burnout 3 - Takedown [$gameKey]"
  private val stem = "BF-$gameKey-1-new"

  @Test fun listsLegacyAndDatedSavesAndKeepsMarkerWithItsArchive() {
    val drive = TestDrive()
    val dated = CloudSaveLayout.archiveStem(stem, 0)
    drive.children("base") {
      file("legacy", "BF-$gameKey-1-old.zip")
      file("legacy-mark", "BF-$gameKey-1-old.ready.txt")
      folder("game1", gameName)
      folder("game2", gameName)
      folder("other", "Other game [DEADBEEF.1]")
    }
    drive.children("game1") { folder("slot1", "Slot 1") }
    drive.children("game2") { folder("slot2", "Slot 1"); folder("local-slot", "Slot 2") }
    drive.children("slot1") {
      file("unconfirmed", "$dated.zip")
      file("unfinished-preview", "$dated.preview.jpg")
    }
    drive.children("slot2") {
      file("complete", "$dated.zip")
      file("mark", "$dated.ready.txt")
      file("preview", "$dated.preview.jpg")
    }
    val folder = GoogleDriveFolder("test", "base", drive.client)
    val prefix = "$gameName/Slot 1/$dated"

    assertEquals(setOf("BF-$gameKey-1-old.zip", "BF-$gameKey-1-old.ready.txt",
      "$prefix.zip", "$prefix.ready.txt", "$prefix.preview.jpg"), folder.names(gameKey, 1))
    assertFalse(drive.visited.contains("other"))
    assertFalse(drive.visited.contains("local-slot"))
    assertArrayEquals("preview".toByteArray(), folder.preview("$prefix.preview.jpg"))
    val target = File.createTempFile("drive-test", ".zip")
    try {
      folder.download("$prefix.zip", target)
      assertEquals("complete", target.readText())
    } finally {
      target.delete()
    }
  }

  @Test fun createsFoldersInSelectedParentAndPublishesDatedArchiveAndPreview() {
    val drive = TestDrive()
    drive.children("base") { folder("existing", "My games") }
    val selected = GoogleDriveFolder("test", "base", drive.client)
    assertEquals(listOf(DriveDirectory("existing", "My games")), selected.directories())
    val custom = GoogleDriveFolder("test", "existing", drive.client).createDirectory("Shared saves")
    assertEquals("existing", drive.created.getValue(custom.id).getJSONArray("parents").getString(0))
    val folder = GoogleDriveFolder("test", custom.id, drive.client)
    val archive = File.createTempFile("drive-test", ".zip")
    try {
      ZipOutputStream(archive.outputStream()).use {
        it.putNextEntry(ZipEntry("frame.jpg"))
        it.write(byteArrayOf(1, 2, 3))
        it.closeEntry()
      }
      val marker = cloudMarker + """{"device":"RG476H · aabbcc"}""".toByteArray()
      folder.publishSave(stem, archive, gameKey, 1, "Burnout 3: Takedown", 0, marker)
      val game = drive.created.entries.single { it.value.getString("name") == gameName }
      val slot = drive.created.entries.single { it.value.getString("name") == "Slot 1" }
      assertEquals(custom.id, game.value.getJSONArray("parents").getString(0))
      assertEquals(game.key, slot.value.getJSONArray("parents").getString(0))
      assertTrue(folder.directories().isEmpty())
      val dated = CloudSaveLayout.archiveStem(stem, 0)
      assertEquals(listOf("$dated.zip", "$dated.preview.jpg", "$dated.ready.txt"), drive.uploads.map { it.second })
      assertTrue(drive.uploads.all { it.first == slot.key })
      assertArrayEquals(marker, drive.markers.getValue("$dated.ready.txt"))
    } finally {
      archive.delete()
    }
  }

  private class TestDrive {
    val visited = ArrayList<String>()
    val created = LinkedHashMap<String, JSONObject>()
    val uploads = ArrayList<Pair<String, String>>()
    val markers = HashMap<String, ByteArray>()
    private val rows = HashMap<String, MutableList<JSONObject>>()
    private val folderType = GoogleDriveFolder.FOLDER_TYPE

    fun children(parent: String, build: Children.() -> Unit) {
      Children(rows.getOrPut(parent) { ArrayList() }, folderType).apply(build)
    }

    class Children(private val rows: MutableList<JSONObject>, private val folderType: String) {
      fun file(id: String, name: String) {
        rows.add(JSONObject().put("id", id).put("name", name).put("mimeType", "application/octet-stream"))
      }

      fun folder(id: String, name: String) {
        rows.add(JSONObject().put("id", id).put("name", name).put("mimeType", folderType)
          .put("capabilities", JSONObject().put("canAddChildren", true)))
      }
    }

    val client = OkHttpClient.Builder().addInterceptor { chain ->
      val request = chain.request()
      val path = request.url.encodedPath
      val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
      fun metadata(): JSONObject = JSONObject(Buffer().let {
        checkNotNull(request.body).writeTo(it)
        it.readUtf8()
      })
      val body = when {
        request.method == "POST" && path == "/drive/v3/files" -> {
          val row = metadata()
          val id = "created-${created.size}"
          created[id] = row
          row.put("id", id).put("capabilities", JSONObject().put("canAddChildren", true))
          rows.getOrPut(row.getJSONArray("parents").getString(0)) { ArrayList() }.add(row)
          row.toString()
        }
        request.method == "POST" && path == "/upload/drive/v3/files" -> {
          val row = metadata()
          uploads.add(row.getJSONArray("parents").getString(0) to row.getString("name"))
          response.header("Location", "https://upload.googleapis.com/session/${uploads.size}")
          ""
        }
        request.method == "PUT" && path.startsWith("/session/") -> {
          val name = uploads[path.substringAfterLast('/').toInt() - 1].second
          if (name.endsWith(".ready.txt")) markers[name] = Buffer().let {
            checkNotNull(request.body).writeTo(it)
            it.readByteArray()
          }
          ""
        }
        request.method == "GET" && path == "/drive/v3/files" -> {
          val query = checkNotNull(request.url.queryParameter("q"))
          val parent = checkNotNull(Regex("'([^']+)' in parents").find(query)).groupValues[1]
          visited.add(parent)
          val visible = rows[parent].orEmpty().filter { "mimeType =" !in query || it.getString("mimeType") == folderType }
          JSONObject().put("files", JSONArray(visible)).toString()
        }
        request.method == "GET" && request.url.queryParameter("alt") == "media" -> path.substringAfterLast('/')
        else -> error("Unexpected request $request")
      }
      response.body(body.toResponseBody("application/octet-stream".toMediaType())).build()
    }.build()
  }
}
