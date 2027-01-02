package fr.digtube

/**
 * Codes des demandes envoyées au système (choix d’un fichier, autorisation…), lus dans [MainActivity.onActivityResult].
 * Réunis ici pour qu’aucun code ne serve deux fois : la réponse partirait vers la mauvaise fonction.
 */
internal object Requests {
    const val OPEN_VIDEO = 40
    const val AUTHORIZE = 41
    const val EXPORT_JSON = 61
    const val EXPORT_CSV = 62
    const val CAPTURE_FOLDER = 63
    const val EXPORT_DIAGNOSTIC = 64
    const val IMPORT_DATA = 65
    const val PICK_IMAGE = 66
    const val PROFILE_AVATAR = 71
    const val PROFILE_BANNER = 72
}
