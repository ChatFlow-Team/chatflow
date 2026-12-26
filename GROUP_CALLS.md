# ChatFlow — groupes et appels audio/vidéo

## Gestion des groupes

- Le bouton **＋ Groupe** dans la barre latérale ouvre le formulaire de création.
- Le créateur définit le nom et ajoute des membres par numéro de téléphone. Le numéro doit correspondre exactement à un compte ChatFlow existant.
- Le créateur est administrateur du groupe. Seuls les administrateurs peuvent ajouter des membres depuis l'en-tête de la conversation.
- Ajouter un membre pendant un appel actif lui envoie aussi une invitation à cet appel lorsque l'administrateur qui l'ajoute participe à l'appel.
- La migration `V7__group_conversation_names.sql` persiste le nom du groupe. Les migrations précédentes ne sont pas modifiées.

## Appels de groupe

- `GROUP_CALL_START <conversationId> <AUDIO|VIDEO>` crée un appel pour un groupe dont l'appelant est membre actif.
- `GROUP_CALL_JOIN <callId>` accepte une invitation.
- `GROUP_CALL_DECLINE <callId>` refuse une invitation.
- `GROUP_CALL_LEAVE <callId>` quitte l'appel ; le dernier participant termine la session.
- `GROUP_CALL_END <callId>` permet à l'organisateur de terminer l'appel pour tous.
- `GROUP_CALL_SIGNAL <callId> <signalType> <targetUserId> <payload>` relaie OFFER, ANSWER ou ICE_CANDIDATE entre participants connectés.
- Le client construit un maillage WebRTC pair-à-pair. La fenêtre affiche les tuiles vidéo ou les participants audio, avec commandes microphone/caméra, quitter et terminer pour tous.
- Le serveur limite à 10 les participants connectés et invités dans un même appel.

Événements : `GROUP_CALL_INVITED`, `GROUP_CALL_PARTICIPANT_JOINED`, `GROUP_CALL_PARTICIPANT_LEFT`, `GROUP_CALL_INVITATION_DECLINED`, `GROUP_CALL_ENDED` et `GROUP_CALL_SIGNAL`.

## Messages audio et vidéo

- Les messages vocaux peuvent être enregistrés depuis le composeur ou envoyés comme fichiers audio.
- Les messages vidéo peuvent être enregistrés depuis le composeur lorsque `MediaRecorder` est disponible, ou envoyés comme fichiers WebM/MP4/MOV.
- Les messages audio et vidéo sont lus directement dans l'historique après téléchargement autorisé par le serveur.
- Taille maximale d'une pièce jointe : 12 Mo.

## Réseau et limites

Le client réutilise le serveur ICE configuré par `chaflow.webrtc.iceServer` ; le serveur STUN Google est utilisé par défaut. Pour un déploiement Internet fiable, configurez un serveur TURN authentifié. STUN seul ne traverse pas tous les NAT et pare-feu.

La topologie mesh crée une connexion WebRTC par paire de participants. Elle convient surtout aux petits groupes ; la charge CPU et réseau augmente rapidement. Pour des réunions plus grandes ou une qualité constante, prévoir un SFU.

Les numéros saisis doivent déjà être inscrits à ChatFlow : l'envoi de SMS ou d'invitations à des personnes sans compte n'est pas inclus. Le retrait de membres et le transfert du rôle administrateur ne sont pas encore exposés dans l'interface.

## Validation

Tests d'intégration ajoutés pour la création de groupe, l'ajout de membres, l'invitation à un appel actif et les transferts vidéo/audio WebM. `node --check src/main/resources/web/messenger.js` passe. Les tests Maven, PostgreSQL/Testcontainers et les essais natifs WebRTC multi-postes doivent encore être exécutés sur un environnement disposant de Maven, Docker, JavaFX et des bibliothèques natives WebRTC.

## Relais TURN (quand une paire de participants ne se connecte pas)

1. Dans le `.env` du serveur, définissez `CHAFLOW_TURN_URLS`, `CHAFLOW_TURN_USERNAME` et `CHAFLOW_TURN_PASSWORD` (voir `.env.example`).
2. Lancez `docker compose --profile turn up -d --build`.
3. Ouvrez sur le pare-feu du serveur : 3478 UDP/TCP et 49160-49400 UDP.

Les clients reçoivent cette configuration du serveur (commande `ICE_CONFIG <token>`) au début de chaque appel ; rien n'est à configurer sur les postes. Les identifiants sont fixes et visibles par tout compte connecté : réservez ce montage à un réseau de confiance.

## Robustesse serveur

- La caméra et le microphone sont ouverts une seule fois par appel de groupe et partagés entre les pairs.
- Au démarrage, le serveur termine les appels restés ouverts après un arrêt.
- Le serveur envoie `PING` toutes les 20 s ; un client qui répondait puis reste muet 60 s est déconnecté et retiré de ses appels.
- Les membres encore invités reçoivent `GROUP_CALL_ENDED` quand l'appel se termine.
