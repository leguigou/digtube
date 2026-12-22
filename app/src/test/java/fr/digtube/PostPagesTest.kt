package fr.digtube

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PostPagesTest {
    private fun post(id: String) = """{"backstagePostThreadRenderer":{"post":{"backstagePostRenderer":{"postId":"$id","contentText":{"runs":[{"text":"Post $id"}]}}}}}"""
    private fun shared(id: String) = """{"backstagePostThreadRenderer":{"post":{"sharedPostRenderer":{"originalPost":{"backstagePostRenderer":{"postId":"$id"}}}}}}"""
    private fun more(token: String) = """{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$token"}}}}"""

    @Test fun readsTheFirstPageAndItsContinuation() {
        val page = JSONObject("""{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":
            {"contents":[{"itemSectionRenderer":{"contents":[${post("a")},${shared("b")},${post("a")},${more("TOKEN1")}]}}]}}}}]}}}""")
        val (posts, token) = PostPages.read(page)
        assertEquals(listOf("a", "b"), posts.map { it.optString("postId") })
        assertEquals("TOKEN1", token)
    }

    @Test fun ignoresContinuationsOfOtherSections() {
        // Comme sur youtube.com : le jeton des posts d’abord, puis ceux d’autres listes de la page.
        val page = JSONObject("""{"a":{"contents":[${post("a")},${more("POSTS")}]},
            "b":{"contents":[${more("OTHER1")}]},"c":{"contents":[${more("OTHER2")}]}}""")
        assertEquals("POSTS", PostPages.read(page).second)
        val reversed = JSONObject("""{"b":{"contents":[${more("OTHER1")}]},"a":{"contents":[${post("a")},${more("POSTS")}]}}""")
        assertEquals("POSTS", PostPages.read(reversed).second)
    }

    @Test fun readsAContinuationAndTheEnd() {
        val next = JSONObject("""{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[${post("c")},${more("TOKEN2")}]}}]}""")
        assertEquals("c" to "TOKEN2", PostPages.read(next).let { it.first.single().optString("postId") to it.second })
        val last = JSONObject("""{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[${post("d")}]}}]}""")
        assertNull(PostPages.read(last).second)
    }

    @Test fun findsTheClientVersion() {
        assertEquals("2.20261214.00.00", PostPages.version("""ytcfg.set({"INNERTUBE_CLIENT_VERSION": "2.20261214.00.00"})"""))
        assertNull(PostPages.version("<html></html>"))
    }
}
