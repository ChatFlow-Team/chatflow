# Vidéo distante noire — correction ciblée et diagnostic

## Constat et degré de certitude

La capture fournie montre un aperçu local, `Appel connecté`, une zone distante noire et un message Socket `Connection timed out`. Le statut CONNECTED est celui du Peer ; ce n'est pas une preuve d'arrivée ou de décodage des images distantes.

Deux défauts de code sont identifiés et corrigés :

1. `receiveCallSignal()` rejetait tout message dont l'identifiant différait de `activeCallId`. Pendant CALL_ACCEPT, l'identifiant entrant était connu dans `incomingCallId`, mais `activeCallId` restait à -1 jusqu'à la réponse. Or le serveur notifie l'appelant avant de renvoyer cette réponse au destinataire. Une OFFER et ses candidats pouvaient donc arriver sur EVENTS et être perdus. Sur l'appel sortant, CALL_ACCEPTED pouvait de même arriver avant la réponse CALL_START et être ignoré.
2. Les envois de signalisation utilisaient l'exécuteur unique partagé par la messagerie, le rafraîchissement de présence et les pièces jointes. Une opération bloquée retardait les offres, réponses et candidats ; une lecture normale peut attendre 12 secondes, une pièce jointe jusqu'à 120 secondes.

Les tests à relais TCP retardé reproduisent l'ordre d'événements du premier défaut sur le vrai serveur et PostgreSQL. Le test d'isolation bloque volontairement l'exécuteur ordinaire et vérifie que la signalisation continue dans l'ordre. **Ces preuves ne démontrent pas que ces défauts étaient l'unique cause de l'appel précis avec Oussama.** Aucun compteur de cet appel n'était disponible. Les tests de signalisation ne prétendent pas vérifier une vidéo native bidirectionnelle.

## Correction

- `CallSignalBuffer` conserve de façon bornée les messages liés à l'appel entrant attendu, ou à un CALL_START en cours. La réponse serveur fixe l'identifiant exact ; les messages d'autres appels sont écartés. L'ordre est conservé et le tampon est vidé après initialisation du média, à la fin et à la déconnexion.
- `MessengerView` réutilise une acceptation arrivée avant CALL_START, sans lancer de média avant confirmation de la requête ni contourner le consentement.
- `CallSignalSender` utilise une file séquentielle dédiée aux envois SDP/ICE. Les appels périmés et les tâches en attente à la fermeture sont écartés. Pas de répétition automatique de SDP ni de modification du protocole.
- `ChaFlowApp` et son exécuteur général restent inchangés : l'isolation est limitée à la signalisation d'appel.
- `SocketClient` distingue les timeouts de connexion et d'attente de réponse pour CALL_*. Les délais existants ne sont pas augmentés.
- Capture microphone/caméra, rôles polite/impolite, rendu vidéo et permissions restent inchangés. Les callbacks vidéo comptent les frames avant de les transmettre aux mêmes VideoView.

## Diagnostics de la nouvelle version

Actifs par défaut pour les nouvelles sessions ; la propriété **JVM du client** `chaflow.calls.diagnostics=false` désactive les compteurs/logs média détaillés. Les erreurs et diagnostics transport restent disponibles. Aucune modification de `.env` n'est requise.

Les journaux associent `call=...` à `media=...`, un numéro de session local, puis fournissent :

- `SDP/ICE in/out=OFFER`, `ANSWER`, `CANDIDATE`, `END_OF_CANDIDATES` : type seulement, sans SDP brut.
- `signal ... before media ready; buffered=true/false` : message conservé ou écarté avant initialisation. `false` peut aussi désigner un ancien appel ou une limite de tampon atteinte.
- `queueMs` / `transportMs` : attente de l'envoi dans sa file dédiée et durée de la requête.
- `timeout phase=connect/response` : distinguer l'accès au serveur de son délai de réponse.
- `local video track submitted`, `onTrack kind=video/audio`, première frame locale/distante, totaux des callbacks vidéo.
- La sélection de caméra préfère un périphérique dont le transport est connu (USB/HDMI/sans fil), puis utilise le premier périphérique si tous les transports sont inconnus. Si plusieurs caméras sont détectées, le bouton « Choisir la caméra » permet de changer de périphérique pendant l'appel. Le journal indique l'index, le nom et le transport sélectionnés.
- Toutes les cinq secondes pendant la vidéo : codecs MIME, dimensions, FPS entrants/sortants, état ICE natif et compteurs RTP vidéo disponibles (`packets*`, `bytes*`, `framesReceived/Decoded/Encoded/Sent`, `packetsLost`).
- Les erreurs asynchrones runtime/peer sont identifiées par classe d'exception sans exporter de message arbitraire susceptible de contenir un SDP.

Les compteurs de frames constatent une livraison au callback, pas une vérification visuelle du canvas. Aucun jeton, mot de passe, image, adresse de candidat, SDP complet ni rapport RTP brut n'est journalisé. Les attributs RTP sont limités à une liste de nombres autorisés, couverte par les tests. La souscription aux statistiques est fermée avec la session.

## Reproduction avec Oussama — restant à exécuter

Après avoir terminé l'appel courant, compiler et relancer les clients avec cette version. Ne pas ouvrir les appareils ni accepter les permissions automatiquement. Pour conserver la console d'un client :

```sh
mvn clean javafx:run 2>&1 | tee /tmp/chatflow-video-call.log
```

1. Vérifier l'aperçu caméra sur **les deux** machines et noter qui appelle.
2. Faire un appel vidéo dans chaque sens, attendre environ 15 secondes et comparer les diagnostics corrélés par call/media sur chaque machine.
3. Contrôler aussi l'audio dans les deux sens, le raccrochage, puis un nouvel appel.

| Observation | Ce qu'elle permet de vérifier ensuite |
| --- | --- |
| `localFrames=0` chez Oussama | Capture caméra locale, permission native ou erreur d'ouverture. |
| Frames locales croissantes mais aucun flux vidéo sortant / codec absent | Ajout de piste, négociation et erreurs Peer chez l'émetteur. |
| Vidéo sortante d'Oussama active, mais aucun `onTrack kind=video` côté réception | Offre/réponse vidéo appliquée et éventuelles erreurs de négociation. |
| Piste reçue mais compteurs RTP entrants vidéo nuls | Émission effective et acheminement média ; CONNECTED seul ne suffit pas. Comparer les deux côtés. |
| Paquets/bytes entrants croissants mais `framesDecoded=0` | Codec, décodage, images clés et erreurs runtime ; ne pas modifier le pare-feu au hasard. |
| Frames distantes croissantes mais zone encore noire | Rendu local ou images réellement noires à la source ; comparer avec l'aperçu de l'autre participant. |
| Timeout de CALL_* et durée transport élevée | Réseau / disponibilité du serveur Socket, distincts du décodage. |
| Message générique de timeout sans timeout CALL_* correspondant | Peut provenir d'une autre requête ; ne pas le présenter comme un échec ICE. |

Aucune désactivation du pare-feu ni modification réseau générale n'est nécessaire à ce diagnostic. Aucun codec ni serveur TURN n'est imposé sans preuve.

## Validation exécutée

- Tests ciblés : 19 réussis, 0 erreur, 0 échec, 0 ignoré.
- `mvn -B -Dapi.version=1.44 clean verify` : BUILD SUCCESS, **107 recensés, 105 exécutés sans échec et 2 graphiques ignorés** par la condition existante `chatflow.uiTests=true`.
- `CallSocketIntegrationTest` : 55 cas réussis, dont 4 nouveaux cas AUDIO/VIDEO avec réponses retardées.
- `CallSignalBufferTest` : 4 cas (acceptation entrante, départ sortant, appels étrangers/périmés, capacité/annulation).
- `CallSignalSenderTest` : 3 cas (indépendance de la messagerie + ordre, erreur sans répétition SDP, raccrochage/fermeture).
- `CallMediaDiagnosticsTest` : 2 cas (liste d'attributs et absence d'export de champs privés, compatibilité mediaType).
- Soit **13 nouveaux cas** au total, sans suppression des tests existants.
- `git diff --check` : réussi.

Les validations Socket utilisent un serveur réel et une base Testcontainers isolée. Elles ne capturent pas le microphone ou la caméra et ne valident pas une vidéo réelle entre deux machines. Aucun redémarrage de l'appel courant ni déclaration de succès graphique manuel.

Fichiers touchés : MessengerView.java, SocketClient.java, CallMediaSession.java, les trois petites classes d'appel citées ci-dessus, les trois nouvelles classes de tests et CallSocketIntegrationTest.java, ainsi que ce document. Ni `.env`, ni `.env.example`, ni le pare-feu n'ont été modifiés par cette correction. La modification locale préexistante de `.env.example` est conservée. Aucun commit ou push.
