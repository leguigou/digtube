package fr.digtube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ProfilePicturesTest {
    private val api = YouTubeAccountApi("")

    @Test
    fun picturesComeFromTheFirstValidChannel() {
        val response = JSONObject("""{"items":[
            {"id":"invalid","snippet":{}},
            {"id":"UC1234567890123456789012","snippet":{"title":"A","thumbnails":{
                "default":{"url":"https://test/small"},"high":{"url":"https://test/large"}}},
                "brandingSettings":{"image":{"bannerExternalUrl":"https://test/banner"}}},
            {"id":"UC1234567890123456789013","snippet":{"title":"B"}}
        ]}""")
        val profile = api.parseProfile(response)
        assertEquals(listOf("A", "B"), profile.channels.map { it.name })
        assertEquals("https://test/large", profile.avatar)
        assertEquals("https://test/banner", profile.banner.substringBefore('='))
    }

    @Test
    fun missingArtworkDoesNotPreventSignInOrBorrowFromAnotherChannel() {
        val response = JSONObject("""{"items":[
            {"id":"UC1234567890123456789012","snippet":{"title":"A"}},
            {"id":"UC1234567890123456789013","snippet":{"title":"B"},
                "brandingSettings":{"image":{"bannerExternalUrl":"https://test/banner"}}}
        ]}""")
        val profile = api.parseProfile(response)
        assertEquals(2, profile.channels.size)
        assertEquals("", profile.avatar)
        assertEquals("", profile.banner)
        assertEquals(emptyList<Channel>(), api.parseProfile(JSONObject()).channels)
    }

    @Test
    fun localImagesStayBoundedWithoutStretchingOrUpscaling() {
        assertEquals(256 to 512, ProfileImage.AVATAR.dimensions(2000, 4000))
        assertEquals(1600 to 400, ProfileImage.BANNER.dimensions(4800, 1200))
        assertEquals(256 to 128, ProfileImage.AVATAR.dimensions(256, 128))
    }
}
