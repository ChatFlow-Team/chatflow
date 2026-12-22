# Sprint 5 — Appels audio/vidéo de groupe

## Objectif et architecture

Sprint 5 ajoute le cycle de vie serveur des appels de groupe à ChatFlow. La signalisation reste transportée par le canal TCP Java Socket authentifié. Les médias doivent être échangés par WebRTC natif.

Cette version cible une topologie **P2P mesh** : chaque participant établit une session WebRTC avec les autres participants connectés. Le plafond serveur est de **10 participants connectés, organisateur compris**. Cette topologie n'est pas un SFU : la charge réseau et CPU augmente rapidement et les essais à 10 postes réels sont indispensables avant production.

## Persistance

La migration `V6__group_calls.sql` crée `chatflow.group_calls` et `chatflow.group_call_participants`. Les migrations V1 à V5 ne sont pas modifiées. Ne supprimez pas le volume PostgreSQL et ne modifiez pas une migration déjà appliquée.

## Commandes Socket

Toutes les commandes exigent un token de session valide :

- `GROUP_CALL_START <conversationId> <AUDIO|VIDEO>` : crée l'appel pour une conversation `GROUPE` dont l'appelant est membre actif et invite les autres membres.
- `GROUP_CALL_JOIN <callId>` : accepte l'invitation. Le serveur verrouille l'appel et refuse un 11e participant.
- `GROUP_CALL_DECLINE <callId>` : refuse l'invitation.
- `GROUP_CALL_LEAVE <callId>` : quitte l'appel. Le dernier participant termine la session.
- `GROUP_CALL_END <callId>` : l'organisateur termine l'appel pour tous.
- `GROUP_CALL_SIGNAL <callId> <signalType> <targetUserId> <payload>` : relaie OFFER, ANSWER ou ICE_CANDIDATE uniquement entre membres connectés de l'appel.

Événements diffusés : `GROUP_CALL_INVITED`, `GROUP_CALL_PARTICIPANT_JOINED`, `GROUP_CALL_PARTICIPANT_LEFT`, `GROUP_CALL_INVITATION_DECLINED`, `GROUP_CALL_ENDED` et `GROUP_CALL_SIGNAL`.

## Contrôles serveur

- Seuls les membres actifs d'une conversation `GROUPE` peuvent créer ou rejoindre un appel.
- Les signaux ne sont relayés qu'entre participants ayant rejoint l'appel.
- L'organisateur seul peut terminer l'appel pour tous.
- Le serveur limite les participants connectés à 10, même en cas de tentatives concurrentes.
- Une déconnexion retire le participant des appels de groupe actifs.

## État de validation

Cette livraison ajoute la persistance, le protocole serveur et les méthodes de transport client. Elle ne doit pas être considérée comme une implémentation Sprint 5 terminée : le gestionnaire JavaFX multi-peer, la fenêtre/grille de groupe, le contrôle des pistes microphone/caméra, le traitement UI des événements d'invitation et les tests natifs à plusieurs clients restent à intégrer et à valider. Ne pas marquer Sprint 5 comme terminé avant ces validations.
