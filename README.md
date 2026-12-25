# ChaFlow — JavaFX + Java Socket Server + PostgreSQL + Flyway + Docker

ChaFlow is a Java 21 desktop messaging application. The JavaFX client communicates with a Java TCP socket server. The server authenticates accounts, manages sessions, user discovery, friend requests, direct conversations and message history. PostgreSQL runs in Docker and Flyway owns every schema change.

## Implemented

- Phone-number registration and login; usernames are unique.
- PBKDF2 password hashing (no plaintext passwords stored).
- Server-issued in-memory session token required for every authenticated operation.
- Account discovery by username, display name or phone number.
- Optional friend system: send, accept, decline and remove friends; list incoming requests and accepted friends.
- Direct conversations can be opened with any registered user, whether or not the two users are friends.
- A unique canonical user pair prevents duplicate private conversations, including concurrent creation attempts.
- Conversation creation and participant insertion run in one database transaction.
- Send and retrieve text messages; server verifies conversation membership before reading or sending.
- Message history is presented oldest-to-newest. The TCP event stream refreshes the selected history and conversation previews as messages arrive.
- Docker Compose starts PostgreSQL and the socket server; Flyway runs automatically at server startup.

## Requirements

- Docker Engine and Docker Compose plugin
- JDK 21 and Maven 3.9+ (to run the JavaFX desktop client locally)

## 1. Start database and socket server

From the project root (where `docker-compose.yml` is located):

```bash
docker compose up --build -d
```

The server waits until PostgreSQL is healthy, then runs all pending Flyway migrations before opening TCP port `5050`.

Check startup:

```bash
docker compose ps
docker compose logs -f chaflow-server
```

The server waits for the PostgreSQL health check, runs pending Flyway migrations, then listens on TCP port `5050`.

## 2. Verify migrations and accounts

```bash
docker compose exec postgres psql -U postgres -d chatflow_db -c "SELECT installed_rank, version, description, success FROM chatflow.flyway_schema_history ORDER BY installed_rank;"
docker compose exec postgres psql -U postgres -d chatflow_db -c "SELECT id_utilisateur, numero_telephone, pseudo, nom_affiche FROM chatflow.utilisateur ORDER BY id_utilisateur;"
```

Migrations:

- `V1__create_chatflow_schema.sql`: users, conversations, participants, messages and recipient statuses.
- `V2__insert_demo_users.sql`: four demo accounts.
- `V3__friends_and_private_conversations.sql`: optional friend requests/friendships, canonical direct-conversation pair, activity timestamp and indexes.

**Do not edit an applied migration.** Add future changes as `V4__...sql`, `V5__...sql`, etc. V3 is additive and does not drop existing tables or messages.

## 3. Run the JavaFX client

Keep Docker running. In another terminal, from the project root:

```bash
mvn clean javafx:run
```

The client defaults to `127.0.0.1:5050` for a client and server running on the same computer.
For another laptop on the LAN, copy `.env.example` to `.env` and set `CHAFLOW_HOST` to the
server desktop's LAN IPv4 address (not `127.0.0.1` and not a stale Tailscale address). Set
`CHAFLOW_PORT=5050` as well. The client reads the host and port from JVM properties first,
then environment variables, then `.env`.

**LAN setup:** on the desktop running Docker, run `hostname -I` and choose its Wi-Fi/Ethernet
IPv4 address (for example `192.168.1.50`). Start the server with `docker compose up -d --build`,
then allow TCP port 5050 through the desktop firewall (`sudo ufw allow 5050/tcp` on Ubuntu).
From each teammate laptop, test `nc -vz 192.168.1.50 5050`. Only after that succeeds, set
`CHAFLOW_HOST=192.168.1.50` in that laptop's `.env` and run `mvn clean javafx:run`.
All teammates must connect to this one server and its one PostgreSQL database. Do not expose
this unencrypted coursework socket directly to the public internet.

You can also override the host/port with JVM properties:

```bash
mvn javafx:run -Djavafx.args="-Dchaflow.host=192.168.1.10 -Dchaflow.port=5050"
```

## 4. Build a native desktop installer

Build on the target operating system; jpackage does not cross-compile installers.
Build the WebView stylesheet and then run `mvn clean install` from the project root:

```bash
npm ci
npm run build:css
mvn clean install
```

- Windows creates `target/ChaFlow-1.0.0.exe` and requires WiX Toolset.
- Linux creates a `.deb` package and requires `dpkg-deb`.
- macOS creates a `.dmg` package.

The installer bundles a Java runtime and JavaFX modules for the build platform.
The desktop client still connects to a separately running ChaFlow socket server.

### Build the WebView stylesheet

After editing the HTML, JavaScript or Tailwind source, run these commands from the project root:

```bash
npm ci
npm run build:css
```

Tailwind CSS 3.4.19 scans the HTML and JavaScript under `src/main/resources/web`.
Commit the generated `chatflow.css` along with its source changes. Maven copies the
HTML, JavaScript, CSS, font and logo from this directory into the client resources.
JavaFX 21.0.6 reads these local resources at launch. Node.js is only used to regenerate
the stylesheet. [Inter 4.1](https://github.com/rsms/inter/releases/tag/v4.1) is bundled as static TrueType fonts with the OFL license.

On an ARM64 Docker host, build and run the TCP server in AMD64 mode because JavaFX
21.0.6's Linux ARM64 artifacts are unavailable in Maven Central:

```bash
DOCKER_DEFAULT_PLATFORM=linux/amd64 docker compose up --build -d
```

Successful registration signs the new account in and opens the messenger directly.
Signing in afterwards opens the welcome screen, where the messenger can be opened.

The messenger opens with a 1216 × 680 content area. Resize it to 880 × 600
to review the compact layout. Docker Compose runs PostgreSQL and the TCP server.
Start the JavaFX client on the host with the Maven JavaFX goal above. The
shaded `target/chaflow-server.jar` is the TCP server entry point.

## 5. Demo accounts

All demo accounts use the password `ChatFlow123!`.

| Display name | Phone number | Username |
|---|---|---|
| Sara Demo | +212600000001 | sara_demo |
| Yassine Demo | +212600000002 | yassine_demo |
| Amina Demo | +212600000003 | amina_demo |
| Omar Demo | +212600000004 | omar_demo |

## 6. How to use the new features

1. Sign in with two different demo accounts (run two client instances to test both sides).
2. In **Find by username or phone number**, search for a registered user.
3. Select **Message** to open or create a direct conversation. No friend request is required.
4. Select **+ Friend** to send a friend request. The recipient sees it under **Friend requests** and can accept or decline.
5. Accepted users appear under **Friends**. Removing a friend does not delete the direct conversation or its message history.
6. Send messages. The other client refreshes messages and conversation previews approximately every three seconds.

## 7. Database and environment configuration

Docker Compose development defaults:

- Database: `chatflow_db`
- User: `postgres`
- Password: `chatflow_dev_password`
- Host PostgreSQL port: `5433` (container port `5432`)
- Socket server port: `5050`

Override `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `POSTGRES_HOST_PORT` in the shell or a local `.env` file. `DB_URL`, `DB_USER`, `DB_PASSWORD` configure the server container. Do not commit real credentials.

The PostgreSQL data is persisted in the named Docker volume `chaflow-postgres-data`.

## 8. Stop services safely

```bash
docker compose down
```

This stops containers but preserves the database volume. **Do not run `docker compose down -v` unless you intentionally want to delete the database and all its data.**

## Security and current scope

This is a coursework/development implementation. The session token is held in server memory and the current TCP connection is not encrypted. Do not expose port `5050` to the public internet. Production deployment needs TLS, persistent/revocable sessions, rate limiting, robust phone-number verification, and a persistent push/event channel. The current client polls for new messages every three seconds; it is not yet a server-push WebSocket-style implementation. Group chat, attachments, read receipts and message editing/deletion are not included in this iteration.


## Application architecture

The code is organized into explicit layers. The existing socket wire format and
database schema are retained.

### JavaFX client (`src/main/java/com/chaflow/client`)

- `view`: the local WebView host and messenger actions. The connection, registration and messenger pages live in `src/main/resources/web`.
- `controller`: UI action coordinators (`AuthController`, `MessengerController`,
  `ChatController`).
- `service`: client use cases and the socket transport adapter (`AuthService`,
  `ChatService`, `SocketService`).
- `model`: client domain records (`User`, `Message`, `Conversation`,
  `FriendRequest`).
- `SocketClient`: low-level implementation of the existing TCP protocol.
- `ChaFlowApp`: JavaFX application entry point and screen lifecycle.

### Socket server (`src/main/java/com/chaflow/server`)

- `SocketServer`: TCP lifecycle, request framing, session lookup and response
  serialization only.
- `controller`: socket-facing request controllers.
- `service`: application use cases and validation (`AuthService`, `ChatService`).
- `auth`: password hashing utilities.
- `repository`: persistence contracts and JDBC repository adapters.
- `dao`: SQL and JDBC mapping, including `ChatDAO` and the existing entity DAOs.
- `model`: persistence/domain records and enums.
- `db` and `config`: shared PostgreSQL DataSource, Flyway and runtime settings.

The server dependency direction is:
`SocketServer -> Controller -> Service -> Repository -> DAO -> PostgreSQL` for both chat and authentication.
The JavaFX client never receives database credentials and only communicates
with the server over the existing socket protocol.

### Verification checklist

After extracting the project, use Java 21 and run:

```bash
cd chatflow/server
mvn clean package
cd ..
mvn clean javafx:run
```

For Docker-backed server startup, from `chatflow/` run:

```bash
docker compose up --build -d
docker compose logs -f chaflow-server
```

Run the manual acceptance checks in this order: create an account, sign out,
sign in, search another account by username and phone, send/accept a friend
request, start a direct conversation, send a message, restart the client, and
confirm message history is still present. The ZIP integrity check is not a
substitute for these runtime integration tests.


## Pièces jointes (images et fichiers)

ChaFlow intègre maintenant un stockage sur disque inspiré de **Ruby on Rails Active Storage**.
Les octets des fichiers ne sont pas enregistrés dans PostgreSQL : la base conserve les métadonnées
(blob) et l'association avec le message (attachment), tandis que les fichiers sont écrits sur disque.

### Fonctionnalités
- Joindre une image ou un fichier depuis la barre de rédaction (bouton `+`).
- Images affichées en aperçu dans la conversation.
- Documents et autres fichiers téléchargeables depuis le message.
- Historique des messages enrichi avec les métadonnées des pièces jointes.
- Contrôle d'appartenance à la conversation avant l'envoi et le téléchargement.
- Taille maximale : **12 Mo par fichier**.

Le flux client est relié de bout en bout : `MessengerView` appelle `ChatController`,
qui délègue à `ChatService`, puis `SocketService` et `SocketClient`. Les méthodes
`uploadAttachment(...)` et `downloadAttachment(...)` sont exposées dans le contrôleur
pour éviter les erreurs de compilation `cannot find symbol` lors du build Maven.
- Le type MIME et le nom du fichier sont conservés ; les fichiers sont téléchargés, pas exécutés par le serveur.

### Organisation du stockage

```text
storage/
├── .local-storage
└── 2a/
    └── 7f/
        └── <generated-file-key>
```

Chaque clé est générée aléatoirement. Le chemin est dérivé des deux premiers groupes de caractères
de la clé, comme dans le service Disk d'Active Storage.

### Base de données et migration

Flyway applique automatiquement `V4__active_storage_attachments.sql` au démarrage du serveur.
Cette migration ajoute uniquement :
- `chatflow.active_storage_blobs` : clé, nom, type MIME, taille et checksum SHA-256 ;
- `chatflow.active_storage_attachments` : association entre un blob et un message.

Les tables métier existantes (`utilisateur`, `conversation`, `participant`, `message`,
`message_destinataire`, etc.) sont conservées. Les messages fichiers utilisent le type déjà prévu
`FICHIER`. Aucune table métier existante n'est remplacée.

### Démarrage avec Docker

Depuis le dossier du projet :

```bash
docker compose up --build -d
docker compose logs -f chaflow-server
```

Le volume Docker `chaflow-storage` conserve les fichiers lorsque le conteneur serveur est recréé.
La base PostgreSQL reste dans son volume indépendant `chaflow-postgres-data`.

Pour inspecter les volumes :

```bash
docker volume inspect chaflow-storage
docker compose down
```

**Attention :** `docker compose down -v` supprime aussi les volumes et donc les données persistantes.
Ne l'utilisez pas si vous souhaitez conserver les fichiers et la base.

### Démarrage local du serveur

Définissez `CHAFLOW_STORAGE_ROOT` si vous souhaitez choisir un autre dossier :

```bash
export CHAFLOW_STORAGE_ROOT="$PWD/storage"
mvn -DskipTests package
java -jar target/chaflow-server.jar
```

Le client JavaFX peut ensuite être lancé avec `mvn javafx:run`.

Pour connecter les autres PC du réseau local : récupérez l'IPv4 LAN du PC serveur avec
`hostname -I`, autorisez `5050/tcp` dans le pare-feu (`sudo ufw allow 5050/tcp`), puis
vérifiez depuis chaque client avec `nc -vz ADRESSE_IP_SERVEUR 5050`. Dans le `.env` de
chaque client, définissez `CHAFLOW_HOST=ADRESSE_IP_SERVEUR` et `CHAFLOW_PORT=5050`.
Ne mettez pas `127.0.0.1` sur les clients distants : cette adresse désigne leur propre PC.
En mode Docker, le serveur écoute sur `0.0.0.0:5050` et le port TCP `5050` est publié.

### Limites et exploitation
- La limite de 12 Mo évite de faire transiter des fichiers illimités dans le protocole socket actuel.
- Les fichiers sont privés : un utilisateur doit être membre actif de la conversation pour les récupérer.
- Prévoir une sauvegarde conjointe de PostgreSQL **et** du volume `chaflow-storage` : sauvegarder uniquement
  la base ne sauvegarde pas le contenu binaire.
- Pour une production exposée sur Internet, ajouter antivirus/scan de contenu, quotas par utilisateur,
  chiffrement au repos, limitation de débit et un mécanisme de nettoyage des blobs orphelins.


## SCRUM-53 — Intégration Socket et cycle de vie JavaFX

Les écrans utilisent les contrôleurs et services existants. Les requêtes passent par
l’exécuteur `chatflow-network` et l’écoute temps réel possède son propre thread.
Les réponses mettent à jour le WebView via `Platform.runLater()`.

À la déconnexion ou à la fermeture, les tâches en attente sont annulées et les
sockets actives sont fermées en arrière-plan. Un thread de nettoyage indépendant
et non daemon laisse le `LOGOUT` se terminer. Les délais de lecture sont de
12 secondes pour les requêtes ordinaires, 120 secondes pour les pièces jointes et
4 secondes pour `LOGOUT` et la négociation du canal d’événements. Le délai de
connexion TCP est de 4 secondes. Une reconnexion crée un nouveau transport.
Si le serveur ne confirme pas la déconnexion, un message apparaît sur le formulaire
de connexion. À la fermeture de l’application, cette erreur est écrite sur stderr.
Une interruption du canal temps réel affiche un bandeau persistant invitant à se
déconnecter puis se reconnecter.

Tests ciblés du transport, avec JDK 21 :

```bash
mvn -B -Dtest=SocketClientTest test
```

Vérification complète avec Docker disponible, comme dans la CI du dépôt :

```bash
mvn -B -Dapi.version=1.44 clean verify
```

Le test JavaFX est activé explicitement et nécessite une session graphique ainsi
que le serveur TCP et PostgreSQL de Compose. Il ouvre deux fenêtres indépendantes,
avec deux comptes et deux canaux temps réel. Un relais TCP local transmet les
requêtes au vrai serveur et simule des coupures sur un seul client. Les scénarios
couvrent l’inscription, la connexion au clavier, les erreurs réseau, les échanges
bidirectionnels, la navigation, l’historique après reconnexion, l’annulation d’une
lecture bloquée, la révocation de session à la fermeture et le maintien de l’autre
client connecté. Un troisième compte fictif sert à vérifier une seconde conversation.

```bash
DOCKER_DEFAULT_PLATFORM=linux/amd64 docker compose up --build -d
mvn -B -Dtest=JavaFxSocketIntegrationTest -Dchatflow.uiTests=true test
```

Utiliser `-Dchatflow.captures=/chemin/absolu` pour enregistrer les captures du test.
Les comptes fictifs `scrum53_*` et leurs messages restent dans la base locale
pour revue. Les volumes Compose existants
sont conservés.

### SCRUM-105 — Erreurs des pièces jointes

Les envois et téléchargements affichent les erreurs réseau, les fichiers absents
ou endommagés et les refus d’accès. Les détails SQL restent dans les journaux du
serveur. Les boutons sont réactivés après une erreur. Un envoi dont la confirmation
est perdue est signalé comme **non confirmé** : consulter l’historique avant de
réessayer, car le serveur peut avoir enregistré le fichier. Aucun renvoi automatique
n’est effectué. La conversation destinataire est capturée avant la lecture du fichier.

Un téléchargement est écrit dans un fichier temporaire `.chatflow-*.part` du dossier
choisi, puis publié seulement après une écriture complète. Le remplacement d’un
fichier existant utilise un déplacement atomique ; si le support ne le permet pas,
l’enregistrement échoue sans modifier l’original et invite à choisir un autre dossier.
Les fichiers incomplets sont nettoyés après échec. Une erreur de nettoyage ne masque
pas la cause initiale ; côté client elle est également signalée à l’utilisateur.
Le serveur supprime ses fichiers créés si la transaction échoue. Une trame TCP
interrompue avant sa fin de ligne est refusée, même si son contenu partiel est valide.

Tests du stockage, du protocole et des écritures locales, avec Docker disponible :

```bash
mvn -B -Dapi.version=1.44 -Dtest=AttachmentFilesTest,SocketFramesTest,AttachmentSocketIntegrationTest,PieceJointeDAOTest,SocketClientTest test
```

Le test JavaFX décrit ci-dessus vérifie aussi les types refusés, une réponse de
téléchargement tronquée, un fichier introuvable, une confirmation d’envoi perdue
et la reprise après erreur avec deux clients et le vrai serveur Compose. Les erreurs
d’écriture locale sont injectées dans `AttachmentFilesTest` (écriture partielle,
droits, dossier absent, publication et nettoyage impossibles) ; ces tests vérifient
la conservation de l’original et l’absence de fichier final incomplet.

### Sprint 4 — Protocole Socket des appels

Le client envoie une commande par connexion TCP sur le port 5050. Les
notifications arrivent sur la connexion persistante ouverte avec `EVENTS`
et le jeton du compte. Côté Java, utiliser `SocketService.startCall` et
`SocketService.listenEvents`. Le client attend l’événement `CONNECTED` pour
confirmer que son canal d’événements est prêt. Les appels réseau de
l’interface doivent rester hors du thread JavaFX.

Sur le fil, les champs sont séparés par des tabulations et la trame se termine
par un saut de ligne. Le premier champ est littéral. Chacun des autres champs
est encodé en UTF-8 puis en Base64 URL sans remplissage.

| Trame | Champs après le premier champ, avant encodage |
| --- | --- |
| `EVENTS` | Jeton de session. La connexion reste ouverte après `OK` et reçoit ensuite les événements. |
| `CALL_START` | Jeton de l’appelant, identifiant numérique du destinataire, type `AUDIO` ou `VIDEO`. |
| `CALL_ACCEPT` | Jeton du destinataire, `callId` reçu dans `CALL_INCOMING`. |
| `CALL_REJECT` | Jeton du destinataire, `callId` reçu dans `CALL_INCOMING`. |
| `CALL_END` | Jeton de l’un des deux participants, `callId` de l’appel. |
| `CALL_SIGNAL` | Jeton de l’un des deux participants, `callId`, type du signal et contenu du signal. |
| `OK` pour une commande d’état | Objet JSON décrivant l’appel et son nouvel état. |
| `OK` pour `CALL_SIGNAL` | Objet JSON `{"sent":true}` après une écriture réussie vers l’autre participant. |
| `ERROR` pour une commande d’appel | Message texte retourné au demandeur, remonté comme `SocketClient.ServerException`. |
| `EVENT` | Objet JSON avec `event` et `data`. Les événements d’état contiennent l’objet d’appel. Pour `CALL_SIGNAL`, voir le contenu ci-dessous. |

L’objet d’appel contient `callId`, `callerId`, `receiverId`, `type`,
`status: "RINGING"` et `createdAt` (date ISO 8601). Le serveur déduit
l’appelant de son jeton. Il exige une conversation privée commune et refuse
notamment un destinataire indisponible, un appel vers soi-même, un type invalide
ou un second appel actif pour l’un des participants.

Seules les connexions d’événements du destinataire reçoivent `CALL_INCOMING`.
L’appelant reçoit `OK` sur sa connexion de requête après l’écriture réussie de
l’événement sur au moins une connexion du destinataire. Cette écriture ne
constitue pas un accusé de réception applicatif. Si aucune écriture ne réussit,
le serveur passe l’appel encore en sonnerie à `MISSED` et renvoie `ERROR`.
Une coupure sur la connexion de requête peut laisser le résultat inconnu du
client, qui ne doit donc pas renvoyer automatiquement la commande.

Pour répondre à un appel, utiliser `SocketService.acceptCall` ou
`SocketService.rejectCall`. Seul le destinataire peut décider, tant que l’appel
est dans l’état `RINGING`. Une seconde décision ou une décision envoyée par
l’appelant est rejetée avec `ERROR`. Le serveur exige que le canal d’événements
de l’appelant soit connecté au moment du contrôle d’acceptation.

Après enregistrement de la décision, le destinataire reçoit l’objet d’appel
dans la réponse `OK`, avec `status: "ACCEPTED"` ou `status: "REJECTED"`.
Le serveur publie l’objet correspondant à l’appelant sur son canal
`EVENTS` avec `CALL_ACCEPTED` ou `CALL_REJECTED`. Une coupure de ce canal
peut empêcher la réception de l’événement même si la décision est enregistrée.
Un appel refusé ne bloque plus le démarrage d’un nouvel appel.

L’appelant ou le destinataire peut terminer l’appel avec
`SocketService.endCall`. Un appel en `ACCEPTED` passe à `ENDED`. La fin
d’un appel encore en `RINGING` le fait passer à `MISSED`. Le participant
qui envoie la commande reçoit l’état final dans la réponse `OK`. Le serveur
publie aussi `CALL_ENDED` avec ce même objet sur les canaux `EVENTS` des
deux participants connectés, y compris l’auteur de la commande. Une
commande répétée ou émise par un tiers retourne `ERROR`. Les participants
peuvent démarrer un nouvel appel après la transition.

Une fois l’appel en `ACCEPTED`, chaque participant peut utiliser
`SocketService.signalCall` pour envoyer une offre SDP (`OFFER`), une
réponse SDP (`ANSWER`) ou un candidat ICE (`ICE_CANDIDATE`).
Le contenu est une chaîne non vide et non blanche de 65 536 unités UTF-16
maximum. Le serveur le relaie tel quel. Les clients doivent utiliser le même
format de contenu, par exemple du SDP multiligne ou un candidat ICE sérialisé
en JSON.

Seul l’autre participant reçoit l’événement `CALL_SIGNAL` sur son canal
`EVENTS`. Son champ `data` contient `callId`, `fromUserId` (déduit du
jeton), `signalType` (en majuscules) et `payload`. Un appel qui n’est pas
accepté, un expéditeur hors de l’appel, un signal invalide ou l’absence de
connexion joignable chez l’autre participant entraîne une réponse `ERROR`.
`{"sent":true}` confirme une écriture Socket côté serveur. La réception
par le client et l’établissement d’une connexion média se vérifient séparément.

#### Routage des événements et droits par appel

Le jeton identifie le compte qui envoie la requête ou ouvre le canal `EVENTS`.
Le serveur choisit les destinataires à partir de l’appel enregistré. Pour
`CALL_START`, le destinataire demandé doit partager une conversation privée
avec l’appelant. Ensuite, connaître un `callId` ou partager une conversation
avec l’un des participants ne donne aucun droit sur cet appel.

| Événement | Comptes qui le reçoivent sur leurs connexions `EVENTS` |
| --- | --- |
| `CALL_INCOMING` | Le destinataire de l’appel. |
| `CALL_ACCEPTED`, `CALL_REJECTED` | L’appelant. |
| `CALL_SIGNAL` | L’autre participant, déterminé à partir du compte émetteur. |
| `CALL_ENDED` | Les deux participants encore joignables, y compris celui qui termine l’appel si son canal est ouvert. |

Seul le destinataire peut accepter ou refuser. Chaque participant peut
terminer l’appel et transmettre un signal dans les états prévus par le
protocole. Un compte tiers reçoit `ERROR` s’il tente l’une de ces actions.

#### Déconnexions et erreurs Socket

Quand le serveur détecte la fermeture ou la rupture du dernier canal
`EVENTS` d’un participant, il met fin à ses appels en cours. Un appel en
`RINGING` passe à `MISSED` et un appel en `ACCEPTED` passe à `ENDED`.
`CALL_ENDED` informe les participants encore joignables de l’état enregistré.
Si le compte conserve un autre canal d’événements, l’appel continue.
Le traitement dépend de la détection de la coupure par TCP. Une perte de réseau
silencieuse peut donc prendre du temps à être détectée.

Côté client, une fermeture inattendue du canal `EVENTS` est remontée au
callback d’erreur de `listenEvents`. Après la fin de l’appel, les participants
peuvent établir un nouvel appel lorsque le canal est de nouveau disponible.
Les événements manqués pendant la coupure ne sont pas rejoués.

Une coupure sur la connexion courte d’une commande est distincte de la perte
du canal `EVENTS`. Une réponse `ERROR` du serveur produit une
`SocketClient.ServerException`. Une réponse absente ou incomplète produit une
`IOException` de transport. Dans ce dernier cas, la commande peut avoir été
appliquée. Par exemple, si la réponse à `CALL_END` est perdue, le canal
`EVENTS` encore ouvert peut recevoir `CALL_ENDED`. Le client ne doit pas
relancer automatiquement la commande.

#### Validation du cycle de bout en bout

Le scénario `twoPeersCompleteACallAndCanCallAgain` utilise deux
`SocketService` indépendants, un serveur TCP réel et un PostgreSQL isolé
sous Docker. Il exécute le même parcours pour les types `AUDIO` et `VIDEO`.

| Étape | Contrôle effectué |
| --- | --- |
| Démarrage | L’appelant reçoit `RINGING`. Le destinataire reçoit `CALL_INCOMING` avec les données du même appel. |
| Acceptation et signalisation | Le destinataire reçoit `ACCEPTED` et l’appelant reçoit `CALL_ACCEPTED`. L’offre et la réponse transitent entre les deux clients. Les candidats ICE sont relayés dans les deux sens. |
| Fin | L’appelant reçoit `ENDED`. Les deux clients reçoivent `CALL_ENDED`, le serveur refuse les signaux tardifs et aucun appel actif ne reste en base. |
| Nouvel appel en sens inverse | L’ancien destinataire appelle à son tour. Le nouvel appel possède un autre identifiant. Le refus déclenche `CALL_REJECTED` et libère à nouveau les participants. |

La suite contient aussi les scénarios ciblés de routage à trois clients et de
coupure TCP. Le test de bout en bout porte sur la signalisation Java Socket,
avec des données SDP et ICE de test. Le transport audio et vidéo, les
périphériques et l’interface JavaFX relèvent de validations séparées.

Résultat de la validation locale du 17 décembre 2026. Les deux cycles ont
réussi. Maven a terminé avec 55 tests réussis, dont les 16 scénarios Socket
d’appel. Le scénario graphique JavaFX à activation explicite était désactivé.

Utiliser JDK 21 et démarrer Docker avant de lancer les tests.

```bash
mvn -B -Dapi.version=1.44 -Dtest=CallSocketIntegrationTest test
mvn -B -Dapi.version=1.44 clean verify
```
