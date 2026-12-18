package fr.digtube

import org.junit.Assert.*
import org.junit.Test

class VideoChatTest {
    @Test fun readsWebVttAndDropsRollingRepeats() {
        val vtt = """WEBVTT
Kind: captions
Language: fr

00:00:00.000 --> 00:00:02.500 align:start position:0%
Bonjour<00:00:01.000><c> à</c><c> tous</c>

00:00:02.500 --> 00:00:05.000
Bonjour à tous
aujourd&#39;hui on pose le carrelage

1
01:02:03.000 --> 01:02:05.000
Fin &amp; merci
"""
        val cues = VideoTranscript.parse(vtt)
        assertEquals(listOf(0.0 to "Bonjour à tous", 2.0 to "aujourd'hui on pose le carrelage", 3723.0 to "Fin & merci"),
            cues.map { (it.first.toInt().toDouble()) to it.second })
        assertEquals("[0:00] Bonjour à tous aujourd'hui on pose le carrelage\n[1:02:03] Fin & merci", VideoTranscript.compact(cues))
    }

    @Test fun keepsPassagesFromTheWholeVideoWhenTooLong() {
        val cues = (0 until 200).map { it * 30.0 to "x".repeat(100) }
        val text = VideoTranscript.compact(cues, limit = 5_000)
        assertTrue(text.length <= 5_200)
        assertTrue(text.startsWith("[0:00]"))
        assertTrue(text.lines().last().startsWith("[1:3")) // la fin de la vidéo (vers 1:37:30) reste représentée
    }

    @Test fun prefersWrittenThenFrenchCaptions() {
        val auto = CaptionTrack("https://a", "fr", true)
        val english = CaptionTrack("https://b", "en", false)
        val french = CaptionTrack("https://c", "fr-FR", false)
        assertEquals(french, VideoTranscript.pick(listOf(auto, english, french)))
        assertEquals(english, VideoTranscript.pick(listOf(auto, english)))
        assertNull(VideoTranscript.pick(emptyList()))
    }

    @Test fun findsTimestampsInAnswers() {
        val text = "Le carrelage commence à 3:08, la cheminée à 1:54 et la fin à 1:02:03 (pas 99:99)."
        assertEquals(listOf(188.0, 114.0, 3723.0), VideoChatText.stamps(text).map { it.second })
        assertEquals(listOf(188.0, 114.0), VideoChatText.stamps(text, duration = 600).map { it.second })
        assertEquals("3:08", text.substring(VideoChatText.stamps(text)[0].first))
    }

    @Test fun cleansMarkdownAndSaysWhenThereIsNoTranscript() {
        assertEquals("Résumé\n• **point** un\n• deux".replace("**", ""), VideoChatText.clean("## Résumé\n- **point** un\n* deux"))
        assertTrue("PAS la transcription" in VideoChatText.system("Titre : x", transcript = false))
        assertFalse("PAS la transcription" in VideoChatText.system("Titre : x", transcript = true))
        val context = VideoChatText.context(Video("abcdefghijk", title = "Salon", channel = "Paul"), null, "Desc", "[0:00] Bonjour")
        assertTrue("Titre : Salon" in context && "Description :\nDesc" in context && "[0:00] Bonjour" in context)
    }
}
