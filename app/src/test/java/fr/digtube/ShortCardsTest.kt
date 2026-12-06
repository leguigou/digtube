package fr.digtube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ShortCardsTest {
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
