# Aperçus PDF côté client

## Diagnostic et architecture

Le projet utilise une séparation MVC avec services applicatifs, adaptateur SocketService,
repositories et DAO JDBC côté serveur. Les dépendances sont injectées par constructeur.
LocalWebView adapte les actions Java aux événements JavaScript ; les événements Socket
actualisent la vue par callbacks. Aucun nouveau pattern ou protocole n'est nécessaire.

Le téléchargement documentaire ajoutait le texte « Télécharger » à un bouton icône,
dans une carte avec une largeur minimale fixe et une césure héritée de la bulle.
Le statut de transfert cumulait une hauteur maximale, overflow-auto et un nom non borné.
Les styles documentaires avaient aussi été ajoutés deux fois au CSS généré, sans source
Tailwind correspondante. Les règles conservées sont maintenant dans ui/tailwind.css.

## Responsabilités

- `PdfPreviewService` : téléchargement authentifié fourni par une fonction, validation de
  signature, décodage PDFBox, comptage des pages, rendu PNG et cache par instance/session.
- `PdfDocumentView` : consultation JavaFX des pages rasterisées et navigation précédente/suivante.
- `MessengerView` : coordination du pont avec ces composants et nettoyage à la déconnexion.
- `messenger.js` : DOM des cartes, métadonnées, erreurs d'aperçu, notifications et SVG.
- `ui/tailwind.css` : dimensions et adaptation des composants ; `chatflow.css` est généré.

Le contrôleur, les services réseau, le serveur, les DAO et les migrations ne sont pas modifiés.
Le même chemin DOWNLOAD_ATTACHMENT authentifié sert aux documents privés et de groupe.
Les octets du PDF ne sont jamais remis au moteur HTML : seule une image PNG y entre.
La consultation native n'exécute ni JavaScript PDF, ni action, ni pièce jointe incorporée.

## Limites et cycle de vie

- PDFBox 3.0.8 ; Java 21 ; java.desktop inclus explicitement dans l'image jlink.
- Document : 12 Mio maximum ; signature `%PDF-` contrôlée avant parsing.
- Une tâche PDF à la fois, file de 32 tâches ; les requêtes simultanées identiques sont réunies.
- Première page seulement pour l'aperçu ; côté maximal 384 px, proportions conservées.
- Aperçus demandés automatiquement à proximité de la zone visible lorsque IntersectionObserver
  est disponible, afin qu'un historique long ne sature pas la file.
- Consultation : une page à la demande, côté maximal 1400 px, sous-échantillonnage activé.
- Cache LRU de 16 documents, 24 Mio maximum, incluant les chaînes PNG ; aucun cache global.
- Échecs réseau mémorisés 30 secondes après les deux reprises ; erreurs permanentes
  conservées jusqu’à éviction. Aucun retry automatique des documents invalides/protégés.
- Cache de flux PDFBox limité à 16 Mio, en mémoire ; aucun fichier PDF temporaire créé.
- Ressources PDFBox fermées par try-with-resources ; images intermédiaires libérées.
- Déconnexion : file annulée, cache vidé, fenêtre documentaire fermée ; les réponses tardives
  ne mettent plus à jour la vue.

Ces limites bornent les entrées, les caches et les sorties raster. Elles ne constituent pas
une limite stricte de toute la heap ou du temps CPU du parseur : un PDF exceptionnellement
complexe peut encore être coûteux. L'annulation par interruption n'est pas une isolation
de processus. Les erreurs réseau et PDF conservent la carte téléchargeable sans inventer
de nombre de pages. Les PDF protégés, même avec un mot de passe utilisateur vide, ne sont
pas prévisualisés. Après éviction d'un document du cache, un nouvel accès le récupère à nouveau.

Les noms entrent dans le DOM par textContent/title. La troncature garde l'extension lorsque
la largeur le permet et le nom complet reste au survol. La sauvegarde existante du fichier,
son extension et ses contrôles de remplacement sont conservés.

## Vérification reproductible

Contrôles statiques et suite standard (Docker Desktop disponible) :

```bash
node --check src/main/resources/web/messenger.js
git diff --check
mvn -B -Dapi.version=1.44 clean verify
```

Test graphique dédié, avec deux WebViews, serveur TCP sur port loopback aléatoire,
PostgreSQL Testcontainers et stockage temporaire isolés :

```bash
mvn -B -Dapi.version=1.44 -Dtest=PdfPreviewIntegrationTest \
  -Dchatflow.pdfUiTests=true -Dchatflow.captures=/tmp/chatflow-pdf-captures test
```

Ce test n'utilise ni .env, ni la base Compose, ni le serveur d'Oussama. La suite standard
exécute les tests PDF unitaires et Socket ; le scénario graphique nécessite l'option ci-dessus.
Les tests incluent PDF une/trois pages, contenu réel, corrompu, vide, protégé, déguisé,
trop volumineux, cache/concurrence, droits d'accès, historique privé/groupe, reconnexion,
intégrité du téléchargement et nom long. Le scénario graphique utilise le vrai pont d'envoi,
les événements Socket, les cartes des deux participants, la consultation, les images,
le redimensionnement et les notifications. La boîte système « Enregistrer sous » doit
encore être vérifiée manuellement pour sauvegarde/annulation/remplacement.

Pour une vérification manuelle sur le serveur local préparé séparément :

```bash
CHAFLOW_HOST=127.0.0.1 CHAFLOW_PORT=5050 mvn javafx:run
```

Ouvrir deux clients avec des comptes locaux distincts. Envoyer des PDF et images en privé
puis dans un groupe ; consulter plusieurs pages ; fermer/réouvrir la conversation et se
reconnecter. Télécharger avec un nom sans extension, annuler une sauvegarde, puis retélécharger.
Vérifier les petites fenêtres, les notifications successives, les PDF protégés et corrompus.
Ne pas utiliser ces actions manuelles sur le serveur distant pour les tests automatiques.

## Stabilisation après revue

Le téléchargement manuel conserve obligatoirement DOWNLOAD_ATTACHMENT : le protocole
ne propose aucune vérification d'autorisation sans retransfert. Le test Socket compte
un transfert pour miniature + consultation, deux avec sauvegarde authentifiée. Ce nombre
n'a pas diminué ; le second transfert est une limite volontaire de sécurité.

Preview conserve maintenant des octets PNG ; Base64 est produit uniquement pour la WebView.
La fenêtre prépare son Image hors thread UI, conserve la dernière page valide, rétablit
les boutons après erreur et offre Réessayer. Une révision ignore les réponses tardives.
Les demandes de pages sont annulées à la fermeture, les miniatures au changement de
conversation. Le Socket bloquant déjà lancé reste soumis au timeout du transport existant.

PreviewException conserve la cause et une catégorie publique sans journaliser les données.
Les erreurs réseau déclenchent au maximum deux reprises après 250 puis 500 ms ; les refus
serveur et documents invalides/protégés ne sont pas repris automatiquement. Les réponses
serveur d'erreur restent textuelles : un refus est traité conservativement comme un document
indisponible, sans prétendre distinguer parfaitement absence et interdiction.
Un refus connu invalide le cache et bloque cet identifiant pour cette instance. Un refus
sur l'historique invalide les documents connus. Déconnexion : destruction de l'instance.
Aucune révocation distante non signalée ne peut être détectée sans requête serveur.

Les notifications reçoivent leur type explicitement depuis Java ; les erreurs ne sont plus
tronquées à trois lignes. Les couleurs restent identiques. Les très longues erreurs peuvent
occuper davantage de hauteur et doivent encore être évaluées manuellement en petite fenêtre.
