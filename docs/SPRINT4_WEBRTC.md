# Sprint 4 — Private audio and video calls

## Included

- One-to-one audio and video call controls in the private conversation header.
- Incoming-call prompt with accept/reject actions.
- Existing authenticated Socket protocol for call lifecycle and SDP/ICE signaling.
- Native WebRTC media engine (`webrtc-java`) with microphone capture, camera capture, remote audio playback and JavaFX remote-video rendering.
- Explicit in-app permission prompt for the microphone before audio calls.
- Explicit in-app permission prompt for both microphone and camera before video calls; declining permission cancels an outgoing call or rejects an incoming call.
- Media-device initialization errors are shown to the user; the native WebRTC device open remains responsible for platform-level OS permission behavior where supported.
- Automatic retry of the real-time Socket event channel after transient failures, using exponential backoff from 1 to 15 seconds; retries stop when the client closes or the server rejects the authenticated session.
- A visible connection banner reports interruptions and successful reconnection.
- Peer cleanup when a call ends, the call window closes, or the user signs out.
- Early signaling messages are queued until the receiving peer is ready.
- Call signaling is started only after the server confirms `ACCEPTED`, matching the server-side call-state rule.

## Configuration

The default ICE server is `stun:stun.l.google.com:19302`. You can override it at launch:

Pass `-Dchaflow.webrtc.iceServer=stun:stun.l.google.com:19302` to the Java launcher when starting the desktop client.

For reliable calls across restrictive NATs and corporate networks, configure a TURN server URL and credentials through your deployment configuration. A public STUN server alone cannot guarantee connectivity in every network. Do not commit TURN credentials to Git.

## Test procedure

1. Start PostgreSQL and the Socket server using the existing Docker Compose setup.
2. Launch two desktop clients with separate accounts.
3. Open the same private conversation on both clients.
4. Start an audio call, accept it on the other client, verify two-way microphone audio, then hang up.
5. Repeat with a video call and verify remote video plus audio in both directions.
6. Repeat with the receiver offline, then with one client closing the call window.

The source archive was updated in an environment without Maven or outbound Maven Central access. The project therefore still needs `mvn -B clean verify` and the two-client media procedure above on a machine with dependency access, camera and microphone hardware before this change can be described as runtime-verified.
