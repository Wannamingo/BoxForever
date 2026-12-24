package com.rfandango.haku_x.online

import org.junit.Assert.assertEquals
import org.junit.Test

class RoomCatalogSearchTest {
  private val arena = CatalogRoom("a", "Halo Arena", "Marta", 1, 2, "es", "expected",
    description = "Casual matches")
  private val practice = CatalogRoom("b", "Тренировка", "Лев", 1, 2, "ru", "optional")
  private val rooms = listOf(arena, practice)

  @Test fun findsWordsAcrossRoomAndHostWithoutChangingSortOrder() {
    assertEquals(listOf(arena), rooms.matchingRoomQuery("  ARENA   marta "))
    assertEquals(listOf(arena), rooms.matchingRoomQuery("marta casual"))
    assertEquals(listOf(practice), rooms.matchingRoomQuery("ТРЕНИРОВКА лев"))
    assertEquals(rooms, rooms.matchingRoomQuery(" \t "))
    assertEquals(emptyList<CatalogRoom>(), rooms.matchingRoomQuery("Arena Лев"))
  }
}
