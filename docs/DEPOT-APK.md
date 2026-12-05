# Dépôt d'APK

Chaque APK produit s'archive sur `/apk/` du serveur du projet (`APK_HUB_URL`),
du plus récent au plus ancien, avec sa version, sa taille et sa date. Les
empreintes SHA-256 sont dans `/apk/index.json` et `/apk/latest.json`.

## Accès et rétention

Le dépôt est **public** (`APK_PUBLIC=1`) : aucun code à saisir, la liste et les
fichiers sont accessibles directement.

Seuls les **4 derniers APK** sont conservés (`APK_KEEP=4`) : à chaque envoi, et
au démarrage du serveur, les plus anciens sont supprimés du volume et de
l'index. Le fichier servi par `latest.apk` n'est jamais supprimé, même s'il
sort de la fenêtre des 4.

```bash
curl "https://digtube.deloffre.fr/apk/index.json"
```

Si tu veux refermer le dépôt : retirer `APK_PUBLIC`, définir `APK_CODE` et
redéployer. Sans ni l'un ni l'autre, le dépôt répond `503` « non configuré »
(fail-closed), tandis que `latest.json` / `latest.apk` restent servis.

## Routes publiques

| Route | Contenu |
|---|---|
| `GET /apk/latest.json` | `{"versionCode": 1, "versionName": "0.1.0", "sha256": "…", "apkUrl": "…/apk/latest.apk", …}` |
| `GET /apk/latest.apk` | le dernier APK |

Depuis DigTube 0.3.1, **Réglages → Mises à jour** utilise ces routes à la
demande. DigTube vérifie la taille, le SHA-256, le nom du paquet, la version
et le certificat de signature avant de proposer l’installation. Si Android
demande d’autoriser DigTube comme source, l’APK vérifié reste disponible au retour.

**Le serveur retient toujours le plus grand numéro de version** (« 0.1.0 (1) » →
code 1). Incrémenter le `versionCode` de `app/build.gradle.kts` à chaque
livraison.

## Dépôt manuel

```bash
curl -X POST --data-binary @app-release.apk \
  -H "X-Admin-Token: $ADMIN_TOKEN" \
  -H "X-Filename: digtube-0.1.0.apk" \
  -H "X-Version: 0.1.0 (1)" \
  -H "X-Note: 2c8b047 · premier build" \
  "https://<hote-du-depot>/apk/upload"
```

Un fichier déposé directement dans le volume (`/data/apk/`) apparaît aussi dans
l'index : le disque fait foi, l'index JSON n'est qu'un complément.

## Dépôt automatique depuis GitHub

Deux chemins, sans doublon :

- `.github/workflows/android.yml` compile l'APK signé sur un tag `vX.Y.Z`,
  dépose l’APK, vérifie les octets servis, puis publie la release GitHub.
- `.github/workflows/apk-depot.yml` (manuel) republie l'APK d'une release
  existante : Actions → *Dépôt APK* → *Run workflow* → saisir le tag.

Configuration, une seule fois, sur le dépôt :

| Type | Nom | Valeur |
|---|---|---|
| secret | `APK_HUB_TOKEN` | la valeur d'`ADMIN_TOKEN` du serveur |
| variable | `APK_HUB_URL` | `https://digtube.deloffre.fr` |

Les secrets de signature (`DIGTUBE_RELEASE_KEYSTORE_BASE64`,
`DIGTUBE_RELEASE_STORE_PASSWORD`) servent au build de release et doivent rester
stables : Android refuse d'installer un APK signé par une autre clé par-dessus
une version déjà installée. Les APK de debug et de release ont des signatures
distinctes, et seul l'APK de release part dans le dépôt.

L'upload ne se déclenche que sur un tag `vX.Y.Z` égal au `versionName` de
`app/build.gradle.kts`. Incrémenter
`versionCode` à chaque livraison : le serveur retient le plus grand.

## Limites

- 200 Mo maximum par fichier, extension `.apk` obligatoire
- rétention automatique : au-delà de `APK_KEEP` (4 par défaut ici), les APK les
  plus anciens sont supprimés du volume et de `/data/apk.json`
