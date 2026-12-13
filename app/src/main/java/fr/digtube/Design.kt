package fr.digtube

/**
 * Échelles de design de DigTube : peu de valeurs, pour que tous les écrans se ressemblent.
 * Le test DesignScaleTest vérifie que les tailles de texte et les arrondis écrits dans le code en font partie.
 */
internal object Design {
    /**
     * Tailles de texte (sp) : légende 12, informations 13, texte et boutons 14, titre de carte ou de ligne 16,
     * titre de section ou de feuille 18, titre d’écran 20 ; pour l’affichage seulement : logo 24,
     * accroches et grands chiffres 28.
     */
    val TEXT_SIZES = setOf(12, 13, 14, 16, 18, 20, 24, 28)

    /**
     * Arrondis (dp) : petit badge 6, puce, bouton carré et petite vignette 12, carte, vignette et tuile 18,
     * feuille et grand conteneur 24 ; les gélules (boutons ronds, barres, poignées) utilisent [PILL].
     */
    val RADII = setOf(6, 12, 18, 24)
}

/**
 * Arrondi « gélule » : Android ramène l’arrondi à la moitié du plus petit côté, les bouts sont donc
 * parfaitement ronds quelle que soit la hauteur de la forme.
 */
internal const val PILL = 999
