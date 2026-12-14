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
}
