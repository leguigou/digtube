package fr.digtube

import android.text.InputType
import android.text.TextUtils
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

/** Réglages → Assistant IA : fournisseur, clé et modèle. */
internal class AiSettings(a: MainActivity) : Ui(a) {
    fun aiControls(box: LinearLayout) {
        var config = library.ai
        box.addView(settingSwitch("Activer l’assistant IA", config.enabled) { config = config.copy(enabled = it); library.ai = config },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        box.addView(label("1 · Fournisseur", 13, muted, true).apply { setPadding(dp(2), dp(10), 0, dp(2)) })
        val url = input("URL de base (…/v1)", config.url).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
        val key = input("Clé API", config.key).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val tip = label("", 12, muted).apply { setPadding(dp(4), dp(2), dp(4), dp(4)) }
        val providers = row()
        // Modèle choisi et liste renvoyée par le fournisseur lors du dernier test de connexion.
        var chosen = config.model
        var available: List<String> = emptyList()
        val connection = column()
        val pickerValue = label("", 16, textColor)
        val pickerHint = label("", 12, muted)
        fun renderPicker() {
            pickerValue.text = chosen.ifBlank { "Choisir un modèle" }
            pickerValue.setTextColor(if (chosen.isBlank()) muted else textColor)
            pickerHint.text = when {
                available.isNotEmpty() -> "${available.size} modèles disponibles · touche pour changer"
                chosen.isBlank() -> "Teste d’abord la connexion pour charger la liste"
                else -> "Teste la connexion pour voir les autres modèles"
            }
        }
        fun renderTip() {
            tip.text = when (config.provider) {
                "lmstudio" -> "LM Studio : onglet Developer › Start Server, active « Serve on Local Network », charge un modèle, " +
                    "puis remplace l’IP par celle de ton PC (même Wi-Fi). Aucune clé n’est nécessaire et rien ne sort de chez toi."
                "ollama" -> "Ollama : lance-le avec OLLAMA_HOST=0.0.0.0 pour qu’il soit joignable depuis le téléphone, puis mets l’IP de ton PC."
                "deepseek" -> "DeepSeek : clé sur platform.deepseek.com. À ma connaissance, son API n’accepte pas les images."
                "claude" -> "Claude : clé sur console.anthropic.com (point d’accès compatible OpenAI)."
                "custom" -> "Tout service compatible OpenAI : indique l’URL qui se termine par /v1."
                else -> "Mets ta clé puis « Tester la connexion » : la liste des modèles de ton fournisseur s’affiche."
            }
        }
        fun renderProviders() {
            providers.removeAllViews()
            AI_PROVIDERS.forEach { provider ->
                providers.addView(chip(provider.name, config.provider == provider.id) {
                    if (config.provider == provider.id) return@chip
                    config = config.copy(provider = provider.id, url = provider.url.ifBlank { url.text.toString() })
                    url.setText(config.url)
                    // Nouveau fournisseur : l’ancienne liste et l’ancien modèle ne valent plus.
                    chosen = provider.model
                    available = emptyList()
                    a.settingsScreen.showKeyResult(connection, null)
                    renderProviders()
                    renderTip()
                    renderPicker()
                })
            }
        }
        renderProviders()
        renderTip()
        box.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(providers) })
        box.addView(tip)
        box.addView(url)
        box.addView(label("2 · Clé API", 13, muted, true).apply { setPadding(dp(2), dp(10), 0, dp(2)) })
        box.addView(key)
        box.addView(label("Facultative pour LM Studio et Ollama.", 12, muted).apply { setPadding(dp(4), 0, 0, dp(4)) })

        fun current() = config.copy(url = url.text.toString().trim(), model = chosen.trim(), key = key.text.toString().trim())
        fun pick(id: String) {
            chosen = id
            config = current(); library.ai = config
            renderPicker()
            notice("Modèle choisi : $id")
        }
        fun manualEntry() = ask("Nom du modèle", "ex. deepseek-chat", 120) { pick(it) }
        fun openModels() {
            if (available.isEmpty()) {
                confirmSheet(Glyph.SPARK, "Aucune liste pour l’instant",
                    "Appuie sur « Tester la connexion » : DigTube vérifie ta clé et récupère les modèles de ton fournisseur. " +
                        "Tu peux aussi saisir le nom à la main.", "Saisir à la main", cancel = "Fermer") { manualEntry() }
                return
            }
            choiceSheet("Choisir un modèle", "${config.providerName} · ${available.size} modèle${if (available.size > 1) "s" else ""}",
                available, chosen, "Filtrer (ex. chat, mini, vision…)", ::pick, "Saisir un autre nom" to { manualEntry() })
        }

        box.addView(button("Tester la connexion", true, Glyph.SPARK) {
            val probe = current()
            if (!probe.url.startsWith("http")) {
                a.settingsScreen.showKeyResult(connection, KeyResult(false, "Indique une URL qui commence par http:// ou https://.", null)); return@button
            }
            connection.removeAllViews()
            connection.addView(funLoader(listOf("On frappe à la porte de ${probe.url.substringAfter("://").substringBefore('/')}…",
                "On vérifie ta clé…", "On récupère la liste des modèles…"), compact = true))
            Thread {
                val outcome = runCatching { AiClient(probe).models() }
                a.runOnUiThread {
                    if (a.isDestroyed) return@runOnUiThread
                    outcome.onSuccess { list ->
                        available = list
                        config = current(); library.ai = config
                        if (list.isEmpty()) {
                            a.settingsScreen.showKeyResult(connection, KeyResult(true, "Connexion réussie, mais le fournisseur ne liste aucun modèle.",
                                "Saisis le nom du modèle à la main."))
                        } else {
                            a.settingsScreen.showKeyResult(connection, KeyResult(true, "Connexion réussie · ${list.size} modèle${if (list.size > 1) "s" else ""}",
                                if (chosen in list) "Modèle actuel : $chosen" else "Choisis maintenant ton modèle dans la liste."))
                            if (chosen !in list) { chosen = ""; openModels() }
                        }
                        renderPicker()
                    }.onFailure {
                        a.settingsScreen.showKeyResult(connection, KeyResult(false, (it as? AiFailure)?.message ?: "Connexion impossible.",
                            (it as? AiFailure)?.detail ?: "${it.javaClass.simpleName}: ${it.message}"))
                    }
                }
            }.start()
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(2)) })
        box.addView(connection)

        box.addView(label("3 · Modèle", 13, muted, true).apply { setPadding(dp(2), dp(12), 0, dp(2)) })
        box.addView(row().apply {
            background = fieldBackground(16)
            setPadding(dp(16), dp(10), dp(14), dp(10))
            minimumHeight = dp(56)
            isFocusable = true
            isClickable = true
            contentDescription = "Choisir le modèle"
            val texts = column()
            texts.addView(pickerValue.apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
            texts.addView(pickerHint)
            addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            addView(icon(Glyph.CHEVRON, accent).apply { rotation = 90f }, LinearLayout.LayoutParams(dp(20), dp(20)))
            setOnClickListener { openModels() }
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(6)) })
        renderPicker()

        box.addView(settingSwitch("Vision : joindre une photo ou une image à analyser", config.vision) {
            config = current().copy(vision = it); library.ai = config
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        box.addView(label("Le modèle doit accepter les images (ex. gpt-4o-mini, Gemini, Claude, Pixtral, ou Gemma 3 / Qwen2.5-VL dans LM Studio).",
            12, muted).apply { setPadding(dp(4), 0, dp(4), dp(4)) })
        box.addView(settingSwitch("Envoyer mes goûts et mes abonnements", config.sharePreferences) {
            config = current().copy(sharePreferences = it); library.ai = config
        })
        box.addView(settingSwitch("Envoyer mon historique de visionnage", config.history) {
            config = current().copy(history = it); library.ai = config
        })

        val result = column()
        val actions = row()
        fun pair(first: View, second: View) {
            actions.addView(first, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, dp(4), dp(4), dp(4)) })
            actions.addView(second, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(4), dp(4), 0, dp(4)) })
        }
        val save = button("Enregistrer", true, Glyph.CHECK) {
            config = current(); library.ai = config
            notice(when {
                config.model.isBlank() -> "Réglages enregistrés. Choisis encore un modèle."
                config.ready -> "Assistant enregistré."
                else -> "Réglages enregistrés. Active l’assistant pour l’utiliser."
            })
        }
        // Essai réel : un petit message envoyé au modèle choisi, pour vérifier qu’il répond.
        val tryModel = button("Essayer", glyph = Glyph.PLAY) {
            val probe = current()
            if (!probe.url.startsWith("http") || probe.model.isBlank()) {
                a.settingsScreen.showKeyResult(result, KeyResult(false, "Teste la connexion puis choisis un modèle.", null)); return@button
            }
            result.removeAllViews()
            result.addView(funLoader(listOf("On dit bonjour à ${probe.model}…", "Le modèle réfléchit…"), compact = true))
            Thread {
                val started = System.currentTimeMillis()
                val outcome = runCatching { AiClient(probe).chat("Tu réponds en un mot.", "Réponds simplement : OK", maxTokens = 20) }
                a.runOnUiThread {
                    if (a.isDestroyed) return@runOnUiThread
                    a.settingsScreen.showKeyResult(result, outcome.fold(
                        { KeyResult(true, "Le modèle répond (${(System.currentTimeMillis() - started) / 100 / 10.0} s).", it.trim().take(120)) },
                        { KeyResult(false, (it as? AiFailure)?.message ?: "Échec de l’essai.",
                            (it as? AiFailure)?.detail ?: "${it.javaClass.simpleName}: ${it.message}") }))
                }
            }.start()
        }
        pair(save, tryModel)
        box.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        box.addView(result)
        box.addView(label("DigTube transmet ta demande, les cinq dernières questions de cette discussion et l’image jointe au fournisseur choisi. " +
            "Les requêtes générées sont recherchées sur YouTube. Le fournisseur reçoit les métadonnées publiques des résultats pour les classer. " +
            "Les J’aime, les « Pas pour moi » et les abonnements sont transmis si tu actives le partage des goûts. " +
            "Le partage des visionnages et de leur fréquence dépend du réglage d’historique. La clé de connexion n’est jamais exportée. " +
            "Les adresses http:// permettent de joindre un serveur local.", 12, muted).apply { setPadding(dp(4), dp(10), dp(4), 0) })
    }
}
