# ChatFlow media and group-call UI update

This update extends the existing desktop/WebView messenger and Java WebRTC implementation.

## Included in this update

- Added a **＋ Groupe** sidebar action with a group-name and member-phone dialog. Group members must already have ChatFlow accounts; phone numbers are resolved against registered accounts.
- Group administrators can add members from the group conversation header. If a group call is active and the administrator is in that call, the new member also receives a live call invitation.
- Added Flyway migration V7 for persistent group conversation names, plus authenticated create/add/list-members socket commands and database authorization.
- Media track state is applied to newly created peer sessions as well as sessions already connected.
- Group-call invitations no longer display the obsolete message claiming that multipoint WebRTC media is still missing.
- The message composer now offers video recording in addition to voice recording and file selection.
- Video messages can be sent as WebM, MP4 or MOV attachments and played inline in the conversation.
- Server attachment validation recognizes MP4/MOV video and distinguishes audio WebM voice notes from video WebM clips using the declared media type after validating the WebM container signature.
- Added PostgreSQL integration tests for group creation/member addition/live-call invitation, plus video upload/download and preserving WebM audio notes.

## Existing group-call architecture

Group calls use the existing authenticated socket signaling and WebRTC peer mesh. The server's current cap is 10 connected participants. For reliable public Internet use, configure an authenticated TURN service; STUN alone will not traverse every NAT/firewall. A mesh topology is intended for small groups, not large meetings.

## Not yet implemented in this update

- Removing members and transferring group administrator rights.
- Sending SMS invitations to phone numbers that do not yet have ChatFlow accounts; this update only resolves existing accounts.
- A full contact-picker with checkboxes and avatars; group creation currently accepts one or more registered phone numbers.

The existing group-call buttons are available after a group conversation has been created.

## Validation

`node --check src/main/resources/web/messenger.js` passed in the build environment. Maven is not installed in this environment, so Java compilation, PostgreSQL integration tests, native WebRTC tests, and packaging could not be run here. Run `mvn clean test` and `mvn clean package` on a machine with Maven, Docker (for Testcontainers), JavaFX, and the native WebRTC runtime before deploying.

## Ajustements demandés : notes vocales, groupes et comptes de test

- Le bouton micro démarre/arrête l'enregistrement via `MediaRecorder`, puis envoie automatiquement le blob audio dans la conversation. Aucun sélecteur de fichier audio n'est ouvert en mode enregistrement.
- Si le moteur WebView ne fournit pas `getUserMedia` ou `MediaRecorder`, l'application affiche un message d'indisponibilité au lieu d'ouvrir un sélecteur de fichiers.
- La création de groupe propose les contacts déjà présents dans la liste d'amis. Les identifiants transmis sont revérifiés côté client Java par rapport à la liste d'amis avant l'appel de création.
- La migration Flyway `V8__insert_eight_demo_contacts.sql` ajoute huit comptes et les relations d'amitié entre les douze comptes de démonstration.

Comptes ajoutés par V8 (mot de passe commun : `ChatFlow123!`) :

| Nom | Identifiant | Téléphone |
|---|---|---|
| Lina Demo | `lina_demo` | `+212600000005` |
| Adam Demo | `adam_demo` | `+212600000006` |
| Nour Demo | `nour_demo` | `+212600000007` |
| Younes Demo | `younes_demo` | `+212600000008` |
| Salma Demo | `salma_demo` | `+212600000009` |
| Amine Demo | `amine_demo` | `+212600000010` |
| Aya Demo | `aya_demo` | `+212600000011` |
| Mehdi Demo | `mehdi_demo` | `+212600000012` |
