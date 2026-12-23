# ChatFlow feature update

## Added in this update
- Audio attachments are accepted by the server (`WEBM`, `OGG`, `WAV`, `M4A`) and stored through the existing server-side attachment storage and PostgreSQL metadata flow.
- The message history renders audio attachments with an inline HTML audio player.
- The composer includes a microphone action. Where `MediaRecorder` and microphone capture are available it records and uploads a voice message; in JavaFX WebView builds without those APIs it opens the audio-file picker as a fallback.
- Existing 12 MiB attachment limit, authenticated conversation membership checks, server-generated storage keys, and attachment download authorization remain in use.

## Existing group-call code found in the supplied project
The project already contains group-call database migrations, DAO lifecycle methods, socket commands, invitations, join/decline/leave/end operations, and WebRTC signaling relay.

## Important limitation (not represented as completed)
The supplied group-call client UI explicitly contains a placeholder for multiparty media. The existing `GROUP_CALL_SIGNAL` event is received by the client but is not connected to a multi-peer native WebRTC media engine, and the current `CallMediaSession` is a one-to-one peer session. Therefore this update does **not** claim live multiparty audio/video is implemented. Group conversation creation/member invitation management is also not exposed as a complete user workflow in the supplied UI. Those require a coordinated server/client feature and real multi-peer WebRTC testing; the existing group-call lifecycle should not be mistaken for a working live group call.
