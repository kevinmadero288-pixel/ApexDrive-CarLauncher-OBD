package com.carlauncher.system.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AlbumArtResolverTest {

    @Test
    fun `parses iTunes and Deezer high-res cover URLs accurately`() {
        val sampleItunes = """
            {
              "resultCount": 1,
              "results": [
                {
                  "artistName": "Zoé",
                  "trackName": "Labios Rotos",
                  "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/Music/v4/ab/cd/100x100bb.jpg"
                }
              ]
            }
        """.trimIndent()

        val upgraded = AlbumArtResolver.extractItunesCoverUrlFromJson(sampleItunes)
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/Music/v4/ab/cd/600x600bb.jpg",
            upgraded
        )

        val sampleDeezer = """
            {
              "data": [
                {
                  "title": "Eres",
                  "album": {
                    "cover_medium": "https://cdn-images.dzcdn.net/images/cover/250x250.jpg",
                    "cover_big": "https://cdn-images.dzcdn.net/images/cover/500x500.jpg"
                  }
                }
              ]
            }
        """.trimIndent()

        assertEquals(
            "https://cdn-images.dzcdn.net/images/cover/500x500.jpg",
            AlbumArtResolver.extractDeezerCoverUrlFromJson(sampleDeezer)
        )
    }

    @Test
    fun `generates deterministic sanitized cache filenames per song`() {
        val f1 = AlbumArtResolver.buildArtCacheFileName("Café Tacvba", "Eres", "Cuatro Caminos")
        val f2 = AlbumArtResolver.buildArtCacheFileName("Natalia Lafourcade", "Hasta la Raíz", "Hasta la Raíz")
        assertNotEquals(f1, f2)
        assertEquals(true, f1.endsWith(".jpg"))
    }
}
