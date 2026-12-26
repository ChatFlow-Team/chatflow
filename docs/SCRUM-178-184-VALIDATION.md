# SCRUM-178 / SCRUM-184 — Déconnexions Socket et limites des tests ICE

Date : 20 décembre 2026. Branche locale : `SCRUM-178-184-diyae`.

## Périmètre et état initial

Le dépôt était propre au début de l'intervention et déjà sur la branche demandée. Aucun changement de branche, modification de main, commit, push, merge ou action Jira.

L'état initial fourni est confirmé par les rapports Surefire préexistants et l'inventaire des tests : **61 cas sur les trois classes ciblées**, tous réussis. Ce chiffre ne désigne pas la suite complète du projet, qui comprend aussi les tests de pièces jointes, DAO, trames et le test graphique conditionnel. La suite complète avant modification n'a pas été réexécutée ; aucun total initial global n'est donc présenté comme mesuré pendant cette intervention.

## Tests présents avant intervention

### CallSocketIntegrationTest — 51 cas

| Méthode | Cas | Couverture existante |
| --- | ---: | --- |
| `startReturnsRingingAndNotifiesOnlyTheReceiver` | 2 | AUDIO/VIDEO, destinataire seul notifié, appels concurrents refusés. |
| `receiverAcceptsAndOnlyCallerGetsAcceptedEvent` | 1 | Acceptation réservée au destinataire, notification à l'appelant et transitions répétées refusées. |
| `receiverRejectsAndCallerCanStartANewCall` | 1 | Refus, notification et nouvelle tentative. |
| `eitherParticipantCanEndTheCall` | 4 | Raccrochage explicite par chaque rôle, sonnerie ou appel accepté, MISSED/ENDED et nouvel appel. |
| `twoPeersCompleteACallAndCanCallAgain` | 2 | Cycle Socket AUDIO/VIDEO, offre/réponse/candidats relayés, signaux interdits avant acceptation et après fin, appel retour. Aucun média natif n'est établi par ce test. |
| `callEventsAndActionsAreRestrictedToTheParticipants` | 1 | Actions et notifications réservées aux participants, canal d'un tiers intact. |
| `unauthenticatedStartDoesNotCreateACall` | 5 | Cinq formes d'authentification absente/invalide/révoquée, aucune création en base. |
| `unauthenticatedActionPreservesCallAndDoesNotNotifyParticipants` | 30 | Actions et états croisés avec cinq formes d'authentification ; instantané SQL inchangé et canaux intacts. |
| `lastEventConnectionResetEndsTheCall` | 2 | RST du dernier canal du destinataire en RINGING/ACCEPTED, notification MISSED/ENDED à l'appelant, absence d'appel actif, reconnexion du destinataire et nouvelle sonnerie. |
| `lostCallEndResponseIsATransportErrorAndPeerStillSeesTheEnd` | 1 | Vraie réponse serveur de CALL_END perdue par un relais local ; erreur transport côté client mais notification de fin aux deux participants. |
| `offlineReceiverCannotBeCalled` | 1 | Destinataire déconnecté par logout. |
| `receiverDisconnectingDuringCreationDoesNotLeaveAnActiveCall` | 1 | Course contrôlée par verrou PostgreSQL entre création et déconnexion, absence d'appel actif orphelin. |

### SocketClientTest — 8 cas

- Erreur de logout retournée à l'appelant.
- Fermeture du client interrompant une requête bloquée.
- Fermeture volontaire du listener sans erreur de déconnexion.
- Fermeture pendant un handshake EVENTS sans réponse.
- Déconnexion EVENTS imprévue signalée au callback d'erreur.
- Réponse malformée classée comme erreur de communication.
- Timeout de logout.
- Conservation d'un message Unicode multiligne dans la trame existante.

### CallMediaSignalTest — 2 cas

- Routage d'un candidat ICE natif et du marqueur de fin de candidats vers `ICE_CANDIDATE`.
- Routage OFFER/ANSWER et rejet d'un type inconnu.

Ces deux cas ne créent aucun transport ICE et ne prouvent aucune connectivité, aucun timeout ICE ni aucun état FAILED.

## Compléments ajoutés

### SCRUM-178

Le test `lastEventConnectionResetEndsTheCall` est conservé et étendu de deux à trois cas : **ajout de la perte du dernier canal de l'appelant pendant un appel AUDIO accepté**. Les deux cas du destinataire restent présents.

Les trois cas vérifient désormais :

1. Une vraie rupture TCP RST du dernier canal EVENTS, sans CALL_END ni LOGOUT de substitution.
2. La notification CALL_ENDED reçue par le participant restant, avec le bon identifiant et le bon statut.
3. Le statut SQL exact, la présence ou absence de `answered_at` et `ended_at`, leur ordre chronologique et la conservation de `answered_at` à la terminaison.
4. L'absence d'appel actif et le refus des signaux tardifs ; l'utilisateur hors ligne ne peut pas être rappelé.
5. La reconnexion avec le même compte, sans réactivation de l'ancien appel.
6. Des messages témoins FIFO sur les canaux reconnectés : toute notification d'appel supplémentaire en attente ferait échouer ces assertions.
7. Un nouveau cycle AUDIO : sonnerie, acceptation, signal relayé, raccrochage, notification aux deux participants et état ENDED en base. L'instantané de l'ancien appel reste inchangé.

Nouveau helper SQL de test : `assertCallDatabaseState`.

Deux nouveaux cas dans `SocketClientTest` :

- `eventListenerReconnectsAfterResetAndDeliversSubsequentCallEvents` : serveur TCP local, première connexion coupée par RST, callback d'erreur, reconnexion automatique avec le même handshake, réception CONNECTED puis CALL_ENDED, fermeture volontaire et EOF côté serveur. Le CALL_ENDED est une trame de fixture ; le véritable nettoyage serveur et SQL est testé séparément par l'intégration ci-dessus.
- `resetDuringIceSignalIsATransportErrorAndNextRequestUsesANewSocket` : perte TCP pendant CALL_SIGNAL, distinction IOException / ServerException, puis nouvelle requête du même client sur une nouvelle socket. Ce test ne démontre pas un échec ICE et n'implémente aucune stratégie automatique de retransmission.

Ces tests sont locaux, avec délais bornés ; ils n'utilisent aucun serveur STUN/TURN.

### SCRUM-184 — signalisation automatisée, échec ICE natif restant à valider

Six entrées sont ajoutées à `CallMediaSignalTest` dans `rejectsMalformedIceSignalingBeforeItCanBeRelayed` : JSON incomplet, racine tableau, objet vide sans message, champ candidat numérique et indices de média négatif / supérieur à 65535.

Chaque entrée vérifie l'exception réelle de `CallMediaSession.signalType()` ; aucun état FAILED n'est fabriqué et aucun mock de Peer ne prétend établir ou faire échouer un transport. Le rejet d'une enveloppe invalide ne démontre pas qu'une chaîne de candidat syntaxiquement acceptée pointe vers un hôte joignable.

### Analyse du parcours natif et limite constatée

`CallMediaSession` crée un runtime WebRtc, un Peer et un microphone ; la caméra n'est ouverte que pour un appel vidéo. Le runtime utilise l'exécuteur JavaFX. Les états natifs sont transmis via `peer.onStateChange` au listener, puis affichés par le code existant de `MessengerView.startMedia`. Un état FAILED n'envoie pas automatiquement CALL_END dans ce parcours : l'affichage de l'état et le raccrochage existant doivent être contrôlés manuellement. Aucun comportement métier supplémentaire n'a été supposé ni ajouté.

Un essai exploratoire hors dépôt a utilisé **deux vrais Peer natifs**, un DataChannel sans microphone/caméra, une liste de serveurs ICE vide et `relayOnly(true)`. OFFER et ANSWER ont réellement été échangés. Aucun FAILED n'a été observé pendant les 20 secondes d'attente ; la fermeture explicite a produit CLOSED. Le résultat est **inconclusif pour un échec ICE**, pas positif. Un timeout d'attente ou CLOSED ne doit jamais être présenté comme FAILED. L'essai n'est pas ajouté à la suite comme test passant.

Ce résultat ne prouve pas qu'un test natif déterministe est impossible dans tout environnement. Il montre que la simple absence de TURN ne fournit pas ici l'observation d'échec recherchée dans le délai essayé. La session applicative demande en outre JavaFX et des appareils réels, et ne propose pas de point d'injection pour un transport isolé. Aucun contournement par réflexion, changement de production, autorisation implicite des appareils ou dépendance publique n'a été ajouté.

Une adresse STUN invalide seule ne force pas l'échec : des candidats host peuvent encore établir la connexion entre deux clients locaux.

## Validation exécutée

| Classe ciblée | Avant | Après | Échecs / erreurs / ignorés après |
| --- | ---: | ---: | --- |
| CallSocketIntegrationTest | 51 | 52 | 0 / 0 / 0 |
| SocketClientTest | 8 | 10 | 0 / 0 / 0 |
| CallMediaSignalTest | 2 | 8 | 0 / 0 / 0 |
| **Total ciblé** | **61** | **70** | **0 / 0 / 0** |

Commande ciblée exécutée :

```sh
mvn -B -Dapi.version=1.44 -Dtest=CallSocketIntegrationTest,CallMediaSignalTest,SocketClientTest test
```

Résultat : BUILD SUCCESS, 70 tests. Cette validation utilise réellement PostgreSQL Testcontainers et le serveur Socket du projet pour l'intégration.

Validation complète exécutée ensuite :

```sh
mvn -B -Dapi.version=1.44 clean verify
git diff --check
```

- `clean verify` : **BUILD SUCCESS**, 102 tests recensés, 0 échec, 0 erreur, 1 ignoré, donc **101 tests exécutés**. Les trois classes ciblées y repassent avec les mêmes totaux : 52 + 10 + 8.
- Le seul test ignoré est `JavaFxSocketIntegrationTest`, désactivé par son annotation conditionnelle tant que `chatflow.uiTests=true` n'est pas fourni. Il n'a pas été supprimé ni modifié ; aucun essai graphique manuel n'est déclaré réussi.
- Les 32 cas supplémentaires de la suite complète sont : PieceJointeDAOTest (13), SocketFramesTest (2), AttachmentFilesTest (9), AttachmentSocketIntegrationTest (7), et JavaFxSocketIntegrationTest (1 ignoré).
- `git diff --check` : code de sortie 0, aucun problème de whitespace.
- Avertissements observés : absence d'implémentation SLF4J, ressources communes lors du shade, option jlink `--compress=2` dépréciée. Ils n'ont pas empêché la validation.
- L'essai Maven initial sous sandbox a été bloqué par les permissions du cache local. Les exécutions ciblée puis complète avec l'accès adapté ont réussi. Aucune assertion n'a été contournée.

Les 9 nouveaux cas paramétrés ou unitaires s'ajoutent aux 61 cas ciblés initiaux ; les renforcements d'assertions dans les deux cas de déconnexion déjà présents ne sont pas comptés comme des tests supplémentaires.

## Procédure manuelle d'échec ICE réel — non exécutée

Effectuer ces opérations dans un environnement de test isolé, sans changer le code ni utiliser de STUN/TURN public. Prévoir deux clients AUDIO dans deux VM ou machines de test distinctes, et un serveur TCP ChatFlow joignable indépendamment. Ne pas utiliser deux processus partageant simplement le même localhost.

1. Noter la version Java, le moteur natif, les OS, la topologie, les adresses et les règles de filtrage. Établir d'abord un appel AUDIO témoin : consentement explicite, échange réel de son, raccrochage et nouvel appel possibles.
2. Relancer les clients avec le paramètre JVM existant `-Dchaflow.webrtc.iceServer=stun:127.0.0.1:3478`, sans serveur sur ce port. Ce réglage évite le STUN public ; il ne suffit pas, à lui seul, à imposer un échec.
3. Dans les réseaux de test uniquement, bloquer tous les chemins directs entre les deux clients, UDP **et TCP**, IPv4 et IPv6, y compris les adresses host découvertes sur les interfaces secondaires. Maintenir les connexions TCP vers le serveur ChatFlow ; ne configurer aucun TURN. Conserver un moyen de revenir aux règles initiales.
4. Lancer un appel AUDIO et l'accepter avec autorisation microphone. Vérifier que CALL_ACCEPT et l'échange de signalisation passent toujours, et que les canaux EVENTS restent actifs. La base peut rester ACCEPTED tant qu'aucun raccrochage n'a été demandé : cet état métier ne signifie pas que l'ICE est connecté.
5. Observer les états natifs au callback `peer.onStateChange` de `CallMediaSession` avec le debugger, ou dans l'affichage existant ; journaliser leur ordre et le délai. Relever séparément l'état ICE sous-jacent si disponible dans le debugger. Ne pas injecter manuellement FAILED dans un listener.
6. Fixer avant l'essai une fenêtre d'observation, par exemple 120 secondes. Un résultat positif pour le scénario d'échec exige un **FAILED réellement émis par le moteur**. Un simple CONNECTING prolongé, DISCONNECTED, une exception JSON/Socket ou un délai dépassé est un résultat différent, à consigner comme tel.
7. Vérifier que l'état reçu est affiché, qu'aucun faux CONNECTED n'est annoncé, que le client reste utilisable et que le raccrochage existant ferme l'appel et libère le microphone. Contrôler CALL_ENDED et `status=ENDED`, `ended_at` en base après ce raccrochage.
8. Restaurer les règles réseau, relancer un appel AUDIO et vérifier son fonctionnement. Refaire l'essai en inversant appelant/destinataire.
9. Pour tester une perte ICE après connexion, partir d'un appel témoin réellement connecté puis appliquer le filtrage direct entre clients sans couper le Socket serveur. Consigner DISCONNECTED et l'éventuel FAILED sans assimiler l'un à l'autre ; contrôler ensuite le raccrochage et un nouvel appel après restauration.

Conserver les observations réelles, les temps, les captures d'états et les limites. Cette procédure ne couvre pas la fonctionnalité vidéo et ne demande aucune modification de son fonctionnement.

## Fichiers modifiés et réalisation

- `src/test/java/com/chaflow/client/CallSocketIntegrationTest.java` : extension du scénario RST existant et vérifications SQL/reconnexion.
- `src/test/java/com/chaflow/client/SocketClientTest.java` : deux scénarios de transport/reconnexion locaux.
- `src/test/java/com/chaflow/client/CallMediaSignalTest.java` : six cas de signalisation invalide, clairement distingués d'un échec ICE.
- `docs/SCRUM-178-184-VALIDATION.md` : ce rapport et la procédure manuelle.

**SCRUM-178 : couverture automatisée demandée réalisée et validée** pour les appels AUDIO en état métier ACCEPTED, sans prétendre établir de média audio natif dans les tests Socket.

**SCRUM-184 : partiel**. La signalisation négative est automatisée et validée ; un véritable échec ICE et sa gestion de bout en bout ne sont pas validés. La limite observée est documentée et la procédure manuelle reste à exécuter. Le ticket ne doit pas être déclaré intégralement validé sur la seule base des tests de signalisation.

Aucun test existant supprimé, aucune modification de production, de l'interface, de la vidéo, des DAO, des migrations ou du protocole. Aucun bug de production n'a été corrigé dans cette intervention.
