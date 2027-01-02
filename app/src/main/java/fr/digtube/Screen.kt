package fr.digtube

internal enum class Screen(val title: String) {
    HOME("Accueil"), CAPTURES("Captures"), SHORTS("Shorts"), CHANNELS("Abonnements"), LIBRARY("Vous"), STUDIO("Atelier"),
    SEARCH("Recherche"), SETTINGS("Réglages"), WATCH("Lecture"), SHORT_PLAYER("Shorts"),
    CHANNEL("Chaîne"), HISTORY("Historique"), LOCAL_PLAYLISTS("Playlists locales"), LOCAL_PLAYLIST("Playlist"),
    CHANNEL_GROUPS("Groupes d’abonnements"), CHANNEL_GROUP("Groupe")
}
