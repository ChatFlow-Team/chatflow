# Sprint 5 — interface de groupe et correction des pièces jointes

## Correctifs inclus
- Ajout des fonctions JavaScript `isAllowedFile`, `startAttachmentUpload` et `retryAttachment`, absentes alors que les événements de sélection de fichier les appelaient.
- Lecture des fichiers avec `FileReader`, encodage Base64, transmission au pont Java et réessai après erreur.
- Conservation de la limite 12 Mio et de la liste stricte PNG/JPG/JPEG/GIF/WEBP/PDF/DOC/DOCX/TXT. Le serveur conserve sa validation MIME/signature.
- Affichage des conversations `GROUPE` existantes dans la liste, en plus des conversations privées.
- Boutons d’appel audio/vidéo de groupe dans l’en-tête d’une conversation de groupe.
- Invitations entrantes avec Rejoindre/Refuser, fenêtre de salle, compteur de participants, Quitter et Terminer pour tous.
- Le compteur serveur indique les participants effectivement `JOINED`; la limite serveur de 10 reste appliquée.

## Limitation importante — média de groupe
Cette livraison ajoute l’interface et le cycle de vie serveur des appels de groupe, mais **ne constitue pas encore un appel audio/vidéo multipoint fonctionnel**. Le moteur natif existant `CallMediaSession` est conçu pour un seul pair; il n’a pas encore de gestionnaire multi-pairs partageant proprement microphone/caméra, ni de commandes caméra/micro réellement reliées aux pistes WebRTC. La salle l’indique explicitement pour éviter de présenter une interface comme un média fonctionnel. Les appels privés existants ne sont pas remplacés.

## Vérifications effectuées
- `node --check src/main/resources/web/messenger.js` : réussi.
- Compilation Java autonome de `ChatDAO` et `GroupCallDAO` avec Java 21 : réussie.
- `pom.xml` XML : valide.
- Compilation Maven complète, exécution Flyway/PostgreSQL, transfert réel de fichiers et appels sur plusieurs clients : non exécutés dans cet environnement (Maven/Docker/PostgreSQL non disponibles).

## Base de données
Aucune modification des migrations V1–V5. La migration V6 existante est conservée. Ne supprimez pas le volume PostgreSQL.
