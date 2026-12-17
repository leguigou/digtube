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
                  "secondRow": {"metadataParts": [
                    {"text": {"content": "Artisan"}},
                    {"text": {"content": "7,8 k vues · il y a 17 h"}}
                  ]},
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
        assertEquals(7800L, result.views)
    }

    @Test fun viewCountsSurviveDuplicateCardsAndIgnoreDatesAndTitles() {
        val data = JSONObject("""
            {"cards":[
              {"reelItemRenderer":{"videoId":"abcdefghijk","headline":{"simpleText":"1 million de vues"}}},
              {"reelItemRenderer":{"videoId":"abcdefghijk","viewCountText":{"runs":[{"text":"12 345 vues"}]}}},
              {"shortsLockupViewModel":{
                "onTap":{"innertubeCommand":{"reelWatchEndpoint":{"videoId":"lmnopqrstuv"}}},
                "overlayMetadata":{"secondaryText":{"content":"1.2M views"}}
              }},
              {"reelItemRenderer":{"videoId":"wxyzabcdefg","headline":{"simpleText":"123 vues"},
                "viewCountText":{"simpleText":"il y a 5 heures"}}}
            ]}
        """)
        assertEquals(listOf(12345L, 1200000L, null), parseShortCards(data, null).map { it.views })
    }
}
