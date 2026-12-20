# SCRUM-155 / SCRUM-161 — Interface des appels

## État Git

- Dépôt initial propre, sur `main`.
- Branche de travail unique : `SCRUM-155-161-diyae`, créée depuis la référence locale `origin/main`, commit `6e38cb9`.
- Actualisation distante impossible : authentification SSH refusée ; essai HTTPS sans accès au dépôt.
- La fraîcheur de cette référence distante reste donc à vérifier avec les accès Git du propriétaire.
- Aucune suppression de branche ou de stash, aucun reset, commit ou push. Branches SCRUM-172 et SCRUM-177 non modifiées.

## Problèmes et solutions

| Fichier | Méthodes / éléments | Rôle et correction |
| --- | --- | --- |
| `src/main/java/com/chaflow/client/ChaFlowApp.java` | `showAuthPage()`, `showMessenger()`, nouveau `replaceContent()` | Une seule Scene, changement de racine ; taille initiale 764 × 604 uniquement à sa création. Suppression des appels de redimensionnement et de recentrage pendant la navigation. |
| `src/main/java/com/chaflow/client/service/MediaPermissionService.java` | `request()` | Dialogue personnalisé blanc et violet, arrondi, icônes adaptées au média, textes français, boutons Refuser / Autoriser. Modalité attachée au propriétaire. Refuser, Échap et fermeture ne donnent aucun consentement. |
| `src/main/java/com/chaflow/client/view/MessengerView.java` | `incomingCall()` | Identité résolue depuis les conversations existantes grâce à `callerId`, avec libellé de secours. Transmission du nom et du type au WebView. |
| Même fichier | `Actions.startCall()`, `acceptCall()`, `rejectCall()`, nouveau `callRequest()` | Verrou côté Java avant le dialogue et la requête ; contrôle de l'appel concerné, restauration des boutons après erreur, rejet en cas de refus des permissions. |
| Même fichier | `serverEvent()`, `callAccepted()`, `startMedia()`, `receiveCallSignal()` existant | Événements terminaux filtrés par identifiant. Initialisation média unique ; callbacks périmés ignorés. Signalisation et composants vidéo WebRTC conservés. |
| Même fichier | `openCallWindow()` | Fenêtre propriétaire du client, réutilisation de la fenêtre existante, position limitée à l'écran du propriétaire. Identité audio, fond sombre, texte lisible, bouton rouge. Vidéo distante centrale et aperçu local dans un coin, commandes dans un pied séparé. |
| Même fichier | `finishCall()`, nouveaux `initials()` et `mediaState()` | Invalidation des callbacks, fermeture de notification et fenêtre, nettoyage média existant ; initiales Unicode et états WebRTC traduits en français. |
| `src/main/resources/com/chaflow/client/calls.css` | Nouvelle feuille JavaFX partagée | Styles du dialogue et des fenêtres d'appel, contrastes, hover, focus et disabled. |
| `src/main/resources/web/messenger.html` | Dialogue entrant | Identité, initiales, type et icônes des actions, description accessible. |
| `src/main/resources/web/messenger.js` | `incomingCall()`, handlers Accepter / Refuser, nouveaux `closeIncomingCall()` / `incomingCallFailed()` | Boutons verrouillés immédiatement, notification conservée pendant le traitement, fermeture depuis Java, focus clavier et Échap. Identifiants bigint conservés en chaînes. |
| `ui/tailwind.css` | Source CSS | Notification responsive, boutons vert et rouge, focus et disabled, réduction des animations. Styles auparavant présents uniquement dans le fichier généré réintégrés à la source pour préserver le rendu. |
| `src/main/resources/web/chatflow.css` | Sortie générée | Régénérée avec `npm run build:css`, sans édition directe. |
| Ce document | Rapport et checklist | Résultats automatisés et scénarios manuels restant à exécuter. |

`CallMediaSession.java` a été analysé et reste inchangé : acquisition des appareils, signalisation SDP/ICE, rendu et fermeture natifs restent dans ce service. Aucun contrôle média fictif, minuterie, changement de protocole, DAO, migration ou ticket Jira.

## Validation automatisée exécutée

- `npm run build:css` : réussite. Avertissement sur la base Browserslist ancienne.
- `node --check src/main/resources/web/messenger.js` : réussite.
- Test ponctuel Node avec DOM simulé : identité et initiales, identifiant supérieur à 2^53, un seul envoi malgré clics répétés, boutons réactivés après erreur, fermeture et suppression de l'identifiant : réussite. Ce contrôle ne teste pas le moteur graphique JavaFX/WebKit.
- `git diff --check` : réussite.
- `mvn -B -Dapi.version=1.44 clean verify` : **BUILD SUCCESS**, 58 tests recensés, 0 échec, 0 erreur, 1 ignoré ; 57 tests exécutés.
- `JavaFxSocketIntegrationTest` est ignoré par son activation conditionnelle `chatflow.uiTests=true`.
- Avertissements de build : journalisation SLF4J sans implémentation, ressources communes lors du shade et option jlink `--compress=2` dépréciée.
- L'exécution Maven initiale sous sandbox a été bloquée par l'accès au cache Maven ; les validations suivantes avec les droits adaptés ont réussi.

## Checklist manuelle — deux clients JavaFX

**Statut : non exécutée.** Utiliser deux comptes reliés par une conversation privée, avec accès au serveur et à PostgreSQL. Faire les essais dans les deux sens, client A vers B puis B vers A. Cocher uniquement après observation réelle.

- [ ] Avant connexion, déplacer et redimensionner A et B ; vérifier taille et position après connexion, inscription si applicable, déconnexion et reconnexion.
- [ ] Sur macOS, tester le mode écran partagé et le plein écran pendant ces transitions ; vérifier le redimensionnement manuel ensuite.
- [ ] Déclencher un appel audio : dialogue microphone français, Refuser annule sans ouvrir les appareils ; fermer le dialogue et appuyer sur Échap ont le même effet.
- [ ] Autoriser le microphone : vérifier l'autorisation native macOS lorsqu'elle est demandée, puis l'audio réel dans les deux sens.
- [ ] Déclencher un appel vidéo : vérifier les icônes caméra et microphone ; Refuser et fermer annulent ; Autoriser respecte aussi les permissions natives.
- [ ] Refuser séparément l'accès natif au microphone puis à la caméra ; vérifier le message d'erreur et la fermeture, sans appareil restant actif.
- [ ] Recevoir un appel audio : nom connu ou libellé de secours, initiales, type audio, notification visible à petite taille.
- [ ] Recevoir un appel vidéo : identité et type vidéo ; navigation Tab, focus visible et refus par Échap.
- [ ] Accepter avec des clics répétés : une seule requête, un seul dialogue, une seule fenêtre ; refus du consentement rejette l'appel.
- [ ] Refuser avec des clics répétés : un seul refus, notification fermée, appelant informé.
- [ ] Annuler côté appelant pendant la sonnerie et pendant le dialogue de consentement du destinataire : notification fermée ; confirmer ensuite le dialogue ne démarre aucun média.
- [ ] Appel audio entrant et sortant : attendre la réponse, observer la connexion puis l'état connecté réel, identité et bouton Raccrocher lisibles.
- [ ] Appel vidéo entrant et sortant : vidéo distante principale, aperçu local limité au coin, commandes accessibles ; redimensionner la fenêtre.
- [ ] Provoquer une perte de connexion : vérifier les états interrompu / erreur et la possibilité de raccrocher.
- [ ] Raccrocher depuis chaque client et fermer une fenêtre d'appel : fermeture des deux côtés, notification supprimée, microphone et caméra libérés.
- [ ] Relancer plusieurs appels successifs : aucune fenêtre dupliquée, aucune ancienne notification ni mise à jour d'état issue de l'appel précédent.
- [ ] Sur plusieurs écrans, déplacer le client puis lancer un appel : fenêtre attachée au bon client et dans les limites de son écran.
- [ ] Après appel terminé, refusé ou en erreur : envoyer et recevoir des messages et une pièce jointe ; vérifier le fonctionnement normal de la messagerie.

## Limites et suite

- Le comportement macOS écran partagé, le rendu et les appareils physiques restent à valider avec les deux clients. Conserver la même Stage et la même Scene évite les interventions forcées de l'application ; JavaFX et macOS conservent la maîtrise du mode natif.
- Les événements Socket contiennent des identifiants mais pas d'avatar ni de nom. Le nom est retrouvé dans les conversations déjà disponibles ; les initiales remplacent l'avatar. Aucun ajout au protocole.
- Les erreurs d'ouverture des appareils ferment l'appel et sont présentées dans le statut de la messagerie ; les erreurs de connexion WebRTC sont visibles dans la fenêtre encore ouverte.
- La taille initiale est celle de l'authentification ; elle n'est plus agrandie automatiquement à l'ouverture de la messagerie. La géométrie n'est pas persistée entre deux lancements du processus.
- Attendre la validation utilisateur après les tests manuels avant tout commit ou push.
