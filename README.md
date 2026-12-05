# DigTube

Application Android native en Kotlin. Android 11 (API 30) ou plus récent.

- **Accueil** mélange les vidéos et les Shorts signalés par les flux publics des chaînes. Sans chaîne suivie ni préférence de chaîne, le fil Découverte présente les publications de NASA et Google for Developers. Les J’aime sont privés et augmentent le rang des vidéos des chaînes correspondantes. Retirer un J’aime diminue cette préférence.
- **Chaînes** accepte un identifiant `UC…` ou un lien `youtube.com/channel/UC…`. Le flux public est disponible sans clé lorsque YouTube publie le flux RSS de la chaîne. Les liens `@nom` et la recherche par mots-clés utilisent une clé [YouTube Data API](https://developers.google.com/youtube/v3/getting-started), à saisir dans Réglages. Tu peux lire une vidéo publique intégrable à partir de son lien sans clé et sans connexion à un compte YouTube.
- **Shorts** rassemble les Shorts signalés par les chaînes et conserve les liens `youtube.com/shorts/…` ajoutés manuellement. La lecture s’ouvre en plein écran. Balaye verticalement ou utilise les commandes Précédent et Suivant du menu du Short. La recherche suggère des vidéos de trois minutes ou moins, car l’API publique ne fournit pas de filtre Shorts.
- **Lecture** démarre à l’ouverture d’une vidéo intégrable et utilise [le lecteur intégré de YouTube](https://developers.google.com/youtube/iframe_api_reference). La qualité, la vitesse, le plein écran et les sous-titres dépendent des commandes que ce lecteur propose pour la vidéo et l’appareil. Un aperçu des commentaires publics est disponible avec une clé YouTube Data API quand la vidéo accepte les commentaires.
- **Vous → Atelier image par image** ouvre un fichier vidéo local et décode chaque image par son index lorsque le format est pris en charge par Android. Le bouton Lire / Pause permet de reprendre la vidéo et de revenir à l’image proche de la position de lecture. Les boutons −1 et +1 parcourent les images décodées. L’export enregistre un seul PNG dans `Pictures/DigTube`.

- **Page chaîne** s’ouvre en touchant l’image de profil ou le nom d’une chaîne. Elle affiche la bannière, l’image de profil, le nombre d’abonnés et de vidéos, la description et les onglets Accueil, Vidéos (récentes, populaires, plus anciennes), Shorts (récents, populaires), En direct, Playlists et Recherche. Sans clé YouTube Data API, la page montre le nom, l’image de profil et les publications récentes du flux public. L’onglet Posts affiche les publications récentes avec leurs images, défilables et numérotées. L’API officielle ne fournit pas les posts : DigTube lit la page publique de la chaîne. Cette lecture est non officielle et peut cesser de fonctionner si YouTube modifie sa page. Seule la première page de posts est disponible.
- **J’aime ♥** s’applique aux vidéos et aux chaînes. Les J’aime restent sur le téléphone et ne sont jamais envoyés à YouTube.
- **Algorithme maison** classe l’accueil et suggère des chaînes à partir des chaînes aimées, des vidéos aimées, des chaînes suivies, des mots qui reviennent dans les titres aimés et de la fraîcheur des vidéos. Les poids, la part de découverte et la durée de mémoire des J’aime se règlent dans **Réglages → Mes recommandations**. Le calcul est local. Avec une clé API, la part découverte lance une recherche par session à partir de tes sujets.
- **Historique et données** : **Réglages → Historique et données** affiche les chiffres clés (vidéos et Shorts vus, J’aime, chaînes suivies, Shorts gardés), les dernières actions et des boutons alignés pour l’historique, l’export JSON (sauvegarde réimportable) ou CSV (tableur) et l’import. La clé API n’est jamais exportée. L’**historique** a trois onglets : **Visionnés** (toutes les vidéos et Shorts regardés, filtres Tout / Vidéos / Shorts, tri par dernier visionnage, plus anciens ou plus regardés, plage de dates de début et de fin, appui long pour retirer une vidéo, 1 000 vidéos conservées au plus), **J’aime** et **Activité** (J’aime, abonnements, lectures, exports et imports, avec ce sur quoi ils portent). Tout reste sur le téléphone. Une sauvegarde automatique `Download/DigTube/digtube-sauvegarde.json` est mise à jour quand tu quittes l’appli et que tes données ont changé. Ce fichier reste sur le téléphone même après une désinstallation. Au premier lancement sans données, DigTube propose de choisir ce fichier pour tout récupérer. Une mise à jour installée par-dessus l’appli conserve les données. Une désinstallation les efface, par exemple pour passer d’un APK de débogage à un APK de Releases, car leurs signatures diffèrent.
- **Avatar** : connecté à YouTube, l’onglet Vous affiche l’image de ta chaîne à la place de l’icône.
- **Tirer pour actualiser** : sur Accueil, Shorts, Abonnements et une page chaîne, tire la page vers le bas quand tu es tout en haut. Les flux sont rechargés et le classement est légèrement brassé pour renouveler les recommandations. Avec une clé API, la découverte pioche d’autres sujets parmi tes centres d’intérêt (une recherche, 100 unités de quota, par actualisation).
- **Recherche** : grande barre avec suggestions pendant la frappe (tes recherches récentes, puis les suggestions publiques de YouTube, service non officiel sans clé qui peut cesser de fonctionner). La flèche d’une suggestion la recopie dans le champ sans lancer la recherche. Champ vide : recherches récentes (effaçables) et idées tirées de tes J’aime. Les recherches récentes restent sur le téléphone.
- **Chaînes dans la recherche** : tape un @pseudo (ex. `@robboroberto`), un lien ou un nom. La chaîne exacte s’affiche en tête avec ses abonnés et un bouton **S’abonner** (abonnement local à DigTube). Sans clé, seuls les @pseudos et liens sont résolus (lecture de la page publique). Avec une clé, des chaînes au nom proche sont aussi proposées (environ 100 unités de quota par recherche). Le bouton **Dernières vidéos** d’une chaîne déplie sa description et ses dernières vidéos en miniatures (flux public, sans clé) ; la correspondance exacte s’ouvre d’office.
- **Apparence** : **Réglages → Apparence** propose Auto (comme le téléphone), Clair ou Sombre « nuit violette » (noir profond, cartes à liseré, halos violet et framboise, dégradé violet → rose).
- **Clé API** : **Réglages → Clé YouTube Data API** teste la clé à l’enregistrement ou avec **Tester la clé** (1 unité de quota) et explique l’erreur : clé invalide, API non activée, quota épuisé ou restriction. Les clés limitées aux applications Android fonctionnent : DigTube envoie son nom de paquet et l’empreinte SHA-1 de sa signature, affichés sur la page.
- **Posts** : chaque image d’un post a un bouton de téléchargement qui l’enregistre dans `Pictures/DigTube` dans son format d’origine.
- **Barre du haut** : elle se cache quand tu fais défiler vers le bas et réapparaît dès que tu remontes.
- **Lecteur Shorts** affiche la chaîne, le bouton Suivre, le titre et une colonne d’actions : J’aime, Partager et Enregistrer. Enregistrer copie l’image affichée par le lecteur, sans l’interface DigTube, dans `Pictures/DigTube`. Les commandes du lecteur YouTube apparaissent sur la capture si elles sont visibles à ce moment-là.

## Compilation

Utilise Android SDK 35 et JDK 17 ou 21. Depuis ce dossier sous Windows :

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
```

Gradle génère l’APK de débogage dans `app/build/outputs/apk/debug/`.

Sur GitHub, [Android DigTube](https://github.com/leguigou/digtube/actions/workflows/android.yml) compile et vérifie l’application. Les exécutions de la branche `main` fournissent un APK de débogage. Quand `main` reçoit un `versionName` qui n’a pas encore de tag, la compilation publie automatiquement l’APK signé dans [Releases](https://github.com/leguigou/digtube/releases) et sur le dépôt APK, et crée le tag `vX.Y.Z`. Pousser un tag `vX.Y.Z` correspondant à `versionName` publie aussi la version. Une fusion sans changement de `versionName` produit seulement un APK de débogage. Utilise les APK de Releases pour les mises à jour successives et pour configurer OAuth avec une signature stable.

## Mises à jour de DigTube

Au lancement, DigTube vérifie le dépôt en arrière-plan. Si une version plus récente existe, un bandeau s’affiche sous la barre du haut de l’Accueil, des Shorts, des Abonnements et de Vous. **Mettre à jour** télécharge et vérifie l’APK, puis ouvre l’installateur Android. La croix masque le bandeau jusqu’au prochain lancement.

Ouvre **Réglages → Mises à jour**, puis touche **Vérifier les mises à jour**. Lorsqu’une version plus récente est disponible, DigTube la télécharge depuis le [dépôt APK](https://digtube.deloffre.fr/apk/), vérifie l’empreinte SHA-256, le paquet Android, la version et la signature, puis propose l’installation. À la première mise à jour, Android peut demander d’autoriser DigTube comme source d’installation. Reviens ensuite dans DigTube et confirme l’installation.

Les APK installés depuis les Releases GitHub et depuis le dépôt DigTube utilisent la même signature de distribution. Chaque tag de version envoie l’APK au dépôt avec la variable GitHub `APK_HUB_URL` et le secret `APK_HUB_TOKEN`. Le workflow vérifie les fichiers accessibles publiquement avant de publier la release GitHub.

## Activer la connexion Google

La rubrique **Vous → Compte YouTube** utilise l’autorisation Google Play Services. DigTube demande le périmètre OAuth `youtube.readonly` pour afficher ta chaîne et tes abonnements par pages. Tu peux suivre dans DigTube une chaîne de ce compte depuis l’onglet **Abonnements**. Les « J’aime » et les suivis DigTube restent locaux.

Dans le projet [Google Cloud](https://console.cloud.google.com/), active **YouTube Data API v3** et configure le consentement OAuth. Si l’application OAuth est en mode test, ajoute le compte Google à la liste des utilisateurs de test. Crée un client OAuth de type **Android** avec le paquet `fr.digtube` et le SHA-1 de l’APK installé. Récupère l’empreinte de l’APK avec `apksigner verify --print-certs` ou consulte l’étape **Vérifier la signature de l’APK** de sa compilation GitHub. Les APK de débogage et de Releases utilisent des signatures distinctes. Le jeton d’accès reste en mémoire. La reconnexion demande un jeton à Google Play Services et la déconnexion efface le profil local. L’autorisation donne accès aux données YouTube sélectionnées via l’API. Le lecteur YouTube intégré garde sa propre session.

## Référence CleanTube

REA et JADX 0.7.1 ont inspecté l’APK CleanTube 12.1.1 (`com.sgebrelibanos.aderaser`), SHA-256 `e07057bb2eb29e0e78fe1ca193252ebe722ca41f0892809a66071d2f691a1bfb`.

| Evidence REA | Observation statique |
| --- | --- |
| `ev_aa8552520b4a186c68871d2cc5bcc4df5e8fe2377f65138eeca1e16e08a2b00b` | Le manifeste déclare `MainActivity` comme activité de lancement. |
| `ev_27beca659002d74ac590ba9755cd30960333ca419bb858d42d840a9232920e6e` | `MainActivity` contient des champs `CTView` et une méthode recevant un `WebView`. |
| `ev_8746cbfa3c633ce766e9393ab28ba8bef0aa67e7d8df6911295c3aadc3e9ce13` | JADX a produit un corps Java pour `MainActivity.onCreate`. Il installe la vue de l’activité et prévoit une vue de repli quand le composant Web est indisponible. |
| `ev_e5de83098ffbbf9ec00c863d4ad6518b1e4a1a60efd7a0ca735158c6935aebe8` | JADX a produit un corps Java pour `CTView.onTouchEvent`, qui traite les actions tactiles et suit des pointeurs. |

DigTube implémente les parcours demandés dans un projet Kotlin indépendant. L’analyse REA était statique. Pour le parcours de compte, les ressources livrées par CleanTube relient l’enregistrement de vidéos et la gestion de l’historique à l’onglet YouTube. La décompilation de `SettingsActivity.onCreate` (`ev_9fc9d84f417f12a07c0a1dc1b57da0652759a8444eab1d99d708c6bde47ba8a8`) ne permet pas d’établir le mécanisme de connexion de CleanTube.