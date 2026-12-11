package fr.digtube

import org.junit.Assert.*
import org.junit.Test

class LocalPlaylistsTest {
    private var persisted: String? = null
    private fun open() = LocalPlaylists({ persisted }, { persisted = it })
    private val video = Video("jNQXAC9IVRw", "Me at the zoo", seconds = 19, explicitShort = true)
    private val other = Video("aqz-KE-bpKQ", "Big Buck Bunny")

    @Test fun watchLaterIsPermanentAndRemovesOnlyItsOwnMembership() {
        val store = open()
        val later = LocalPlaylists.WATCH_LATER
        val playlist = store.create("À voir", video)!!
        store.add(later, other)
        store.add(later, video)
        store.add(later, video)
        assertEquals(listOf(video, other), open().get(later)?.videos)
        assertFalse(store.rename(later, "Autre"))
        store.delete(later)
        store.remove(later, video.id)
        assertEquals(listOf(other), open().get(later)?.videos)
        assertEquals(listOf(video), open().get(playlist.id)?.videos)
    }

    @Test fun playlistEditsPersistAcrossInstances() {
        val store = open()
        val playlist = store.create(" Voyage ", video)!!
        assertNull(store.create("voyage"))
        store.add(playlist.id, other)
        assertTrue(store.rename(playlist.id, "Vacances"))
        store.move(playlist.id, other.id, -1)
        val restored = open().get(playlist.id)!!
        assertEquals("Vacances", restored.name)
        assertEquals(listOf(other, video), restored.videos)
        store.delete(playlist.id)
        assertNull(open().get(playlist.id))
    }
}
