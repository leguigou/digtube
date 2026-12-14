package fr.digtube

import org.junit.Assert.*
import org.junit.Test

class ChaptersTest {
    @Test fun readsChaptersWrittenInADescription() {
        val chapters = Chapters.fromDescription("Chapters:\n00:00 - Intro\n00:20 - Removing the old wallpaper\n" +
            "01:18 - Raking and plastering\n1:02:03 Fin")
        assertEquals(listOf(0.0, 20.0, 78.0, 3723.0), chapters.map { it.start })
        assertEquals("Intro", chapters[0].title)
        assertEquals("Removing the old wallpaper", chapters[1].title)
        assertEquals("Fin", chapters[3].title)
        assertEquals("Fin (bonus)", Chapters.fromDescription("Intro - 0:00\n1:00 Suite.\n2:00 Fin (bonus)")[2].title)
        assertEquals("Intro", Chapters.fromDescription("Intro - 0:00\n1:00 Suite.\n2:00 Fin (bonus)")[0].title)
    }

    @Test fun readsHtmlDescriptions() {
        val chapters = Chapters.fromDescription("<a href=\"x\">0:00</a> Début<br>" +
            "<a href=\"y\">2:30</a> Milieu<br><a href=\"z\">5:00</a> Fin &amp; bonus")
        assertEquals(listOf("Début", "Milieu", "Fin & bonus"), chapters.map { it.title })
    }

    @Test fun followsYouTubeRules() {
        assertTrue(Chapters.fromDescription("0:00 A\n1:00 B").isEmpty())
        assertTrue(Chapters.fromDescription("0:10 A\n1:00 B\n2:00 C").isEmpty())
        assertTrue(Chapters.fromDescription("0:00 A\n2:00 B\n1:00 C").isEmpty())
        assertTrue(Chapters.fromDescription("Rendez-vous à 20:30 ce soir").isEmpty())
    }

    @Test fun findsTheCurrentChapter() {
        val chapters = listOf(Chapter(0.0, "A"), Chapter(20.0, "B"), Chapter(78.0, "C"))
        assertEquals(0, Chapters.indexAt(chapters, 5.0))
        assertEquals(1, Chapters.indexAt(chapters, 20.0))
        assertEquals(2, Chapters.indexAt(chapters, 500.0))
        assertEquals("1:18", Chapters.clock(78.0))
        assertEquals("1:02:03", Chapters.clock(3723.0))
    }

    private val board = Storyboard(listOf("https://i.ytimg.com/sb/x/M0.jpg", "https://i.ytimg.com/sb/x/M1.jpg"),
        frameWidth = 320, frameHeight = 180, totalCount = 15, durationPerFrame = 2000, columns = 3, rows = 3)

    @Test fun findsTheStoryboardFrameShownAtATime() {
        assertEquals(ChapterFrame("https://i.ytimg.com/sb/x/M0.jpg", 0, 0, 320, 180), board.frameAt(0.0))
        // 9 s → image 4 : 2e ligne, 2e colonne de la première planche.
        assertEquals(ChapterFrame("https://i.ytimg.com/sb/x/M0.jpg", 320, 180, 320, 180), board.frameAt(9.0))
        // 20 s → image 10 : 2e image (2e colonne) de la seconde planche.
        assertEquals(ChapterFrame("https://i.ytimg.com/sb/x/M1.jpg", 320, 0, 320, 180), board.frameAt(20.0))
        // Au-delà de la fin : la dernière image (14), jamais une planche qui n’existe pas.
        assertEquals(ChapterFrame("https://i.ytimg.com/sb/x/M1.jpg", 640, 180, 320, 180), board.frameAt(500.0))
        assertNull(board.copy(urls = emptyList()).frameAt(3.0))
        assertNull(board.copy(durationPerFrame = 0).frameAt(3.0))
    }

    @Test fun givesEachChapterItsOwnFrameWhenYouTubeRepeatsTheVideoThumbnail() {
        val same = "https://i.ytimg.com/vi/x/hqdefault.jpg"
        val chapters = listOf(Chapter(0.0, "Intro", same), Chapter(1.0, "Court", same), Chapter(20.0, "Suite", same))
        val small = board.copy(frameWidth = 160, frameHeight = 90, urls = listOf("https://i.ytimg.com/sb/x/small.jpg"))
        val framed = Chapters.withFrames(chapters, listOf(small, board), duration = 30.0)
        // Les planches les plus nettes sont choisies ; l’image est prise 2 s après le début (0,5 s pour un chapitre de 1 s).
        assertEquals(listOf(board.frameAt(0.5), board.frameAt(3.0), board.frameAt(22.0)), framed.map { it.frame })
        assertEquals(chapters.map { it.thumbnail }, framed.map { it.thumbnail })
    }

    @Test fun keepsRealChapterThumbnailsAndListsWithoutStoryboards() {
        val real = listOf(Chapter(0.0, "A", "https://i.ytimg.com/a.jpg"), Chapter(60.0, "B", "https://i.ytimg.com/b.jpg"))
        assertEquals(real, Chapters.withFrames(real, listOf(board), 120.0))
        val plain = listOf(Chapter(0.0, "A"), Chapter(60.0, "B"), Chapter(90.0, "C"))
        assertEquals(plain, Chapters.withFrames(plain, emptyList(), 120.0))
        assertEquals(plain, Chapters.withFrames(plain, listOf(board.copy(totalCount = 0)), 120.0))
        // Sans miniature du tout, les planches donnent quand même une image à chaque chapitre.
        assertTrue(Chapters.withFrames(plain, listOf(board), 120.0).all { it.frame != null })
    }
}
