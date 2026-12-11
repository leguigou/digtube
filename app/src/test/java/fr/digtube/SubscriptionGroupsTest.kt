package fr.digtube

import org.junit.Assert.*
import org.junit.Test

class SubscriptionGroupsTest {
    private val first = Channel("UC_x5XG1OV2P6uZZ5FSM9Ttw", "Première")
    private val second = Channel("UCLA_DiR1FfKNvjuUpBHmylQ", "Deuxième")
    private var persisted: String? = null
    private fun open() = SubscriptionGroups({ persisted }, { persisted = it })

    @Test fun changingVisibleMembersPreservesSubscriptionsAbsentFromTheLoadedAccountPage() {
        val store = open()
        val group = store.create(" Sciences ")!!
        assertNull(store.create("sciences"))
        store.setVisibleMembers(group.id, setOf(first.id, second.id), setOf(first.id, second.id))
        store.setVisibleMembers(group.id, setOf(first.id), emptySet())
        val restored = open().get(group.id)!!
        assertEquals("Sciences", restored.name)
        assertEquals(listOf(second), restored.channels(listOf(first, second)))
        assertTrue(restored.channels(listOf(first)).isEmpty())
        assertTrue(store.rename(group.id, "Technologie"))
        assertEquals("Technologie", open().get(group.id)?.name)
        store.delete(group.id)
        assertTrue(open().all().isEmpty())
    }

    @Test fun publicationsAreLimitedToTheGroupAndKeepTheIndexedShortClassification() {
        val old = Video("jNQXAC9IVRw", channelId = first.id, published = "2024-01-01T10:00:00Z", explicitShort = true)
        val fresh = Video("aqz-KE-bpKQ", channelId = first.id, published = "2024-01-02T10:00:00Z")
        val outsider = Video("BaW_jenozKc", channelId = second.id, published = "2024-01-03T10:00:00Z")
        assertEquals(listOf(fresh, old), newestGroupVideos(setOf(first.id), listOf(old),
            listOf(outsider, fresh, old.copy(explicitShort = false))))
    }
}
