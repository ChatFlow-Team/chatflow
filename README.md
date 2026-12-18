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
Run `mvn clean install` from the project root:

- Windows creates `target/ChaFlow-1.0.0.exe` and requires WiX Toolset.
- Linux creates a `.deb` package and requires `dpkg-deb`.
- macOS creates a `.dmg` package.

The installer bundles a Java runtime and JavaFX modules for the build platform.
The desktop client still connects to a separately running ChaFlow socket server.

### Regenerate the WebView stylesheet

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


## Sprint 4 — Appels audio et vidéo (signalisation)

Le module ajoute la gestion des appels privés entre deux comptes :

- `CALL_START` : création d'un appel audio/vidéo et notification du destinataire connecté ;
- `CALL_ACCEPT` / `CALL_REJECT` : réponse du destinataire ;
- `CALL_END` : terminaison par l'un des participants ;
- `CALL_SIGNAL` : relais authentifié des messages WebRTC `OFFER`, `ANSWER` et `ICE_CANDIDATE`.

Les appels sont enregistrés dans `chatflow.calls` via la migration Flyway `V5__calls.sql`. Le serveur vérifie les deux participants, les transitions d'état et l'accès aux signaux ; les événements ne sont transmis qu'à l'autre participant de l'appel. Un utilisateur doit être connecté au canal Socket pour recevoir un appel entrant.

### Limite média à connaître

Le serveur ne transporte pas la voix ni la vidéo : WebRTC établit le flux média entre les deux clients. L'interface inclut les commandes et le code WebRTC côté JavaScript, mais **JavaFX WebView ne garantit pas la disponibilité de `RTCPeerConnection` et `navigator.mediaDevices.getUserMedia`**. Dans les versions de WebView où ces API sont absentes ou où l'accès au microphone/caméra n'est pas autorisé, la signalisation fonctionne mais le média ne peut pas démarrer depuis l'application desktop. Il faut alors intégrer un moteur/client WebRTC compatible (ou ouvrir une interface web dans un navigateur compatible) et configurer les permissions caméra/micro.

Pour un déploiement sur différents réseaux, un serveur TURN authentifié est également nécessaire dans la plupart des environnements NAT/firewall. Le code de démonstration utilise un serveur STUN public uniquement ; ce n'est pas une configuration de production.

### Protocole d'appel

Tous les messages suivent le protocole texte existant : chaque champ est encodé en Base64 URL-safe et séparé par une tabulation. Le canal `EVENTS` existant reste le canal serveur-vers-client. Les commandes `CALL_*` utilisent le même jeton de session que les autres opérations authentifiées.


## Sprint 4 — Native audio/video calling

The desktop client uses the native `webrtc-java` engine (`dev.onvoid.webrtc`) and its JavaFX `VideoView` integration. Audio/video capture no longer depends on `navigator.mediaDevices`, `getUserMedia` or `RTCPeerConnection` inside JavaFX WebView. The WebView remains responsible for the existing messenger UI and call accept/reject controls; a native JavaFX call window renders video and owns the native media lifecycle.

### Call flow

1. The caller sends `CALL_START` through the existing TCP socket server (port `5050`).
2. The receiver gets `CALL_INCOMING` on the existing authenticated `EVENTS` connection and accepts or rejects.
3. After acceptance, both desktop clients create a native WebRTC peer. Exactly one peer is polite: the receiver.
4. The native engine generates SDP and ICE messages. The client maps them to the existing `OFFER`, `ANSWER` and `ICE_CANDIDATE` call-signal types and sends them over the existing TCP protocol.
5. WebRTC negotiates the media path and sends audio/video peer-to-peer, preferring UDP where available. STUN assists discovery; TURN credentials can be supplied for restrictive networks.
6. Ending, rejecting, disconnecting or closing the messenger releases the peer, microphone, camera and native runtime.

The Docker server continues to handle authentication, call authorization, signaling and PostgreSQL persistence only. It does not capture, mix or relay media. The native WebRTC dependencies are excluded from the shaded server JAR and remain client-side dependencies.

### Run on Ubuntu

Install the desktop native runtime libraries if they are missing:

```bash
sudo apt-get update
sudo apt-get install -y libx11-6 libxext6 libxfixes3 libxdamage1 libxtst6 libxrandr2 libxcomposite1 libglib2.0-0 libgbm1 libdrm2
```

Then rebuild and launch the client (keep the Docker server/database running):

```bash
mvn clean javafx:run
```

Optional TURN configuration is passed to the desktop JVM, not Docker:

```bash
mvn javafx:run -Djavafx.args="-Dchaflow.turn.url=turn:YOUR_TURN_HOST:3478 -Dchaflow.turn.username=YOUR_USERNAME -Dchaflow.turn.password=YOUR_PASSWORD"
```

The default STUN URL is `stun:stun.l.google.com:19302` and can be overridden with `-Dchaflow.stun=stun:HOST:PORT`. Public STUN alone does not guarantee connectivity through symmetric NAT or restrictive firewalls; production deployment needs a properly configured TURN service and secure credential delivery. Never commit TURN passwords.

### Verification status and limitations

The source now contains the native WebRTC client, TCP signaling adapter, JavaFX call window, and cleanup wiring. A successful ZIP build/integrity check does not prove device access or end-to-end calling. Run Maven compilation and test with two separate desktop clients on the target OS, verify microphone/camera permissions and devices, and validate TURN fallback on a network that blocks direct peer connectivity.
