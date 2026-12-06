package fr.digtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InitialPageDataTest {
    @Test fun readsAMobileLiteralAndPreservesEscapedBackslashesAndQuotes() {
        val page = """<script>var ytInitialData = '\x7b\x22label\x22:\x22l\'argile\x22,\x22raw\x22:\x22\\\\x41\x22\x7d';
            |var other = '\x7b';</script>""".trimMargin()
        val data = checkNotNull(initialPageData(page))
        assertEquals("l'argile", data.getString("label"))
        assertEquals("\\x41", data.getString("raw"))
    }

    @Test fun desktopObjectAndTruncatedMobileLiteral() {
        val desktop = """<script>window["ytInitialData"] = {"key":42};</script>"""
        assertEquals(42, checkNotNull(initialPageData(desktop)).getInt("key"))
        assertNull(initialPageData("""var ytInitialData = '\x7b\x22key\x22"""))
    }
}
