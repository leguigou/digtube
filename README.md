# DigTube

Application Android native en Kotlin. Android 11 (API 30) ou plus récent.

- **Pour toi** affiche les dernières publications de tes chaînes suivies et de celles de tes vidéos aimées lorsque leur identifiant est disponible. Les J’aime sont privés et augmentent le rang des vidéos des chaînes correspondantes. Retirer un J’aime diminue cette préférence.
- **Chaînes** accepte un identifiant `UC…` ou un lien `youtube.com/channel/UC…`. Le flux public est disponible sans clé lorsque YouTube publie le flux RSS de la chaîne. Les liens `@nom` et la recherche par mots-clés utilisent une clé [YouTube Data API](https://developers.google.com/youtube/v3/getting-started), à saisir dans Réglages. Tu peux lire une vidéo publique intégrable à partir de son lien sans clé et sans connexion à un compte YouTube.
- **Shorts** conserve les liens `youtube.com/shorts/…` ajoutés manuellement. Balaye verticalement ou utilise Précédent et Suivant. La recherche suggère des vidéos de trois minutes ou moins, car l’API publique ne fournit pas de filtre Shorts.
- **Lecture** utilise [le lecteur intégré de YouTube](https://developers.google.com/youtube/iframe_api_reference). La qualité, la vitesse, le plein écran et les sous-titres dépendent des commandes que ce lecteur propose pour la vidéo et l’appareil.
- **Atelier** ouvre un fichier vidéo local et décode chaque image par son index lorsque le format est pris en charge par Android. Le bouton Lire / Pause permet de reprendre la vidéo et de revenir à l’image proche de la position de lecture. Les boutons −1 et +1 parcourent les images décodées. L’export enregistre un seul PNG dans `Pictures/DigTube`.

## Compilation

Utilise Android SDK 35 et JDK 17 ou 21. Depuis ce dossier sous Windows :

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
```

Gradle génère l’APK de débogage dans `app/build/outputs/apk/debug/`.

## Référence CleanTube

REA et JADX 0.7.1 ont inspecté l’APK CleanTube 12.1.1 (`com.sgebrelibanos.aderaser`), SHA-256 `e07057bb2eb29e0e78fe1ca193252ebe722ca41f0892809a66071d2f691a1bfb`.

| Evidence REA | Observation statique |
| --- | --- |
| `ev_aa8552520b4a186c68871d2cc5bcc4df5e8fe2377f65138eeca1e16e08a2b00b` | Le manifeste déclare `MainActivity` comme activité de lancement. |
| `ev_27beca659002d74ac590ba9755cd30960333ca419bb858d42d840a9232920e6e` | `MainActivity` contient des champs `CTView` et une méthode recevant un `WebView`. |
| `ev_8746cbfa3c633ce766e9393ab28ba8bef0aa67e7d8df6911295c3aadc3e9ce13` | JADX a produit un corps Java pour `MainActivity.onCreate`. Il installe la vue de l’activité et prévoit une vue de repli quand le composant Web est indisponible. |
| `ev_e5de83098ffbbf9ec00c863d4ad6518b1e4a1a60efd7a0ca735158c6935aebe8` | JADX a produit un corps Java pour `CTView.onTouchEvent`, qui traite les actions tactiles et suit des pointeurs. |

DigTube implémente les parcours demandés dans un projet Kotlin indépendant. L’analyse REA était statique et limitée aux déclarations et méthodes ci-dessus.