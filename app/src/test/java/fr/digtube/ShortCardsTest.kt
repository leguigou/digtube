package fr.digtube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ShortCardsTest {
    @Test fun rssCategoryComesFromTheShortsTabRegardlessOfDuration() {
        val regular = Video("abcdefghijk", title = "Vidéo classique", seconds = 13)
        val portrait = Video("lmnopqrstuv", title = "Short long", seconds = 179, views = 12)
        val unknownDuration = Video("wxyzabcdefg", title = "Short RSS")
        val knownShort = Video("hijklmnopqr", explicitShort = true)
        val marked = markShorts(listOf(regular, portrait, unknownDuration, knownShort),
            setOf(portrait.id, unknownDuration.id))
        assertEquals(listOf(regular, portrait.copy(explicitShort = true),
            unknownDuration.copy(explicitShort = true), knownShort), marked)
    }

    @Test fun publicSearchKeepsTheCreatorFromTheCardAvatar() {
        val author = "UC0123456789abcdefghijkL"
        val data = JSONObject("""
            {
              "shortsLockupViewModel": {
                "onTap": {"innertubeCommand": {"reelWatchEndpoint": {"videoId": "abcdefghijk"}}},
                "belowThumbnailMetadata": {
                  "primaryText": {"content": "Poterie"},
                  "avatar": {"avatarViewModel": {"endpoint": {"innertubeCommand": {
                    "browseEndpoint": {"browseId": "$author"}
                  }}}}
                }
              }
            }
        """.trimIndent())
        val result = parseShortCards(data, null).single()
        assertEquals("Poterie", result.title)
        assertEquals(author, result.channelId)
    }
}
