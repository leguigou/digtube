package fr.digtube

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AiAgentTest {
    private val day = 86_400_000L
    private val now = 1_800_000_000_000L
    private val a = Video("aaaaaaaaaaa", "Recette rapide", "Cuisine Facile", "UC" + "a".repeat(22), seconds = 600)
    private val b = Video("bbbbbbbbbbb", "Pain maison", "Boulange", "UC" + "b".repeat(22), seconds = 900)
    private val hidden = Video("ccccccccccc", "Masquée", "Interdite", "UC" + "c".repeat(22))

    private fun data(history: Boolean = true, searches: MutableList<String> = mutableListOf()) = AgentData(
        watched = listOf(
            Watched(a, false, now - day, now - 3 * day, 3, engagement = .9),
            Watched(b, false, now - 40 * day, now - 40 * day, 1, engagement = .4)
        ),
        followed = listOf(Channel(a.channelId, a.channel)), loved = emptyList(), liked = emptyList(), disliked = emptyList(),
        hidden = setOf(hidden.channelId), dislikedIds = emptySet(), shareHistory = history, sharePreferences = true, now = now,
        search = { query, _ -> searches += query; listOf(b, hidden) },
        channelVideos = { emptyList() }, profiles = { emptyMap() }
    )

    private fun call(id: String, name: String, args: JSONObject) = JSONObject().put("role", "assistant").put("content", "")
        .put("tool_calls", JSONArray().put(JSONObject().put("id", id).put("type", "function")
            .put("function", JSONObject().put("name", name).put("arguments", args.toString()))))

    @Test fun runsToolsThenAnswersWithKnownVideosOnly() {
        val searches = mutableListOf<String>()
        val sent = mutableListOf<JSONArray>()
        val replies = ArrayDeque(listOf(
            call("1", "rechercher_videos", JSONObject().put("requete", "pain")),
            call("2", "repondre", JSONObject().put("texte", "Voici une idée.").put("videos", JSONArray()
                .put(JSONObject().put("id", b.id).put("raison", "Pain"))
                .put(JSONObject().put("id", "zzzzzzzzzzz").put("raison", "Inventée"))))
        ))
        val turn = AiAgent({ messages, _ -> sent += JSONArray(messages.toString()); replies.removeFirst() }, data(searches = searches)).run("Du pain ?", emptyList())
        assertEquals(listOf("pain"), searches)
        assertEquals("Voici une idée.", turn.plan.summary)
        assertEquals(AiMode.ASSISTANT, turn.plan.mode)
        assertEquals(listOf(b.id), turn.hits.map { it.video.id })
        assertTrue(turn.note.isNotBlank())
        // Le résultat de l’outil est renvoyé au modèle, sans la chaîne masquée, avec « déjà vue ».
        val tool = (0 until sent[1].length()).map { sent[1].getJSONObject(it) }.single { it.optString("role") == "tool" }
        assertEquals("1", tool.getString("tool_call_id"))
        val videos = JSONObject(tool.getString("content")).getJSONArray("videos")
        assertEquals(1, videos.length())
        assertTrue(videos.getJSONObject(0).getBoolean("deja_vue"))
    }

    @Test fun historyToolsFollowTheSetting() {
        val names = { d: AgentData -> AgentTools(d).definitions().let { l -> (0 until l.length()).map { l.getJSONObject(it).getJSONObject("function").getString("name") } } }
        assertTrue("historique" in names(data()))
        assertFalse("historique" in names(data(history = false)))
        assertFalse("statistiques" in names(data(history = false)))
        val result = AgentTools(data(history = false)).runCatching { run("historique", JSONObject()) }
        assertTrue(result.isFailure)
    }

    @Test fun statisticsCountOnlyThePeriod() {
        val stats = AgentTools(data()).run("statistiques", JSONObject().put("jours", 30))
        assertEquals(1, stats.getInt("videos"))
        assertEquals("Cuisine Facile", stats.getJSONArray("chaines").getJSONObject(0).getString("chaine"))
        val history = AgentTools(data()).run("historique", JSONObject().put("chaine", "boul"))
        assertEquals(b.id, history.getJSONArray("videos").getJSONObject(0).getString("id"))
    }

    @Test fun plainTextAnswerAndStepLimit() {
        val text = AiAgent({ _, _ -> JSONObject().put("role", "assistant").put("content", "Bonjour") }, data()).run("Salut", emptyList())
        assertEquals("Bonjour", text.plan.summary)
        var rounds = 0
        var lastTools: JSONArray? = null
        val looping = AiAgent({ _, tools -> rounds++; lastTools = tools; call("$rounds", "statistiques", JSONObject()) }, data())
        assertThrows(AiOutputFailure::class.java) { looping.run("?", emptyList()) }
        assertEquals(AiAgent.MAX_STEPS, rounds)
        assertEquals(1, lastTools!!.length())
    }
}
