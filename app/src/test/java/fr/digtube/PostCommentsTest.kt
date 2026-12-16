package fr.digtube

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PostCommentsTest {
    private val cursor = PostCursor("2.1", "first")

    private fun continuation(value: String) = """
        {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$value"}}}}
    """

    @Test fun onlyUsesTheDiscussionSection() {
        val html = """
            {"INNERTUBE_CLIENT_VERSION":"2.1"}
            var ytInitialData = {"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[
              {"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                {"itemSectionRenderer":{"contents":[${continuation("other")}]}},
                {"itemSectionRenderer":{"targetId":"comments-section","contents":[${continuation("first")}]}}
              ]}}}}
            ]}}};
        """
        assertEquals(cursor, PostComments.start(html))
        assertEquals("fr", cursor.request().getJSONObject("context").getJSONObject("client").getString("hl"))
    }

    @Test fun skipsNestedReplyTokensAndUnrelatedEntities() {
        val data = JSONObject("""
            {"onResponseReceivedEndpoints":[
              {"reloadContinuationItemsCommand":{"targetId":"comments-section","continuationItems":[
                {"commentThreadRenderer":{"replies":{"contents":[${continuation("reply")}]},
                    "commentViewModel":{"commentViewModel":{"commentKey":"a"}}}},
                ${continuation("more")}
              ]}}
            ],"frameworkUpdates":{"entityBatchUpdate":{"mutations":[
              {"payload":{"commentEntityPayload":{"key":"b"}}},
              {"payload":{"commentEntityPayload":{"key":"a","author":{"displayName":"Alice"},
                "properties":{"publishedTime":"hier","content":{"content":"Bravo !"}},
                "toolbar":{"likeCountNotliked":"7","replyCount":"2"}}}}
            ]}}}
        """)
        val (items, next) = PostComments.parse(data, cursor)
        assertEquals(listOf(PublicComment("Alice", "Bravo !", 7L, "hier", 2)), items)
        assertEquals(cursor.copy(token = "more"), next)
    }

    @Test fun lastPageStopsEvenIfTokenRepeats() {
        val data = JSONObject("""
            {"onResponseReceivedEndpoints":[{"appendContinuationItemsAction":{
                "targetId":"comments-section","continuationItems":[${continuation("first")}]
            }}]}
        """)
        assertNull(PostComments.parse(data, cursor).second)
    }

    @Test(expected = IllegalStateException::class)
    fun invalidResponseIsRetryable() {
        PostComments.parse(JSONObject(), cursor)
    }
}
