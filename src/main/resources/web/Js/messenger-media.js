'use strict';

// Messages vocaux et vidéo : enregistrement et lecture.

let voiceRecording = false;
let videoRecorder = null;
let videoChunks = [];
let videoStream = null;
let videoRecording = false;
let voiceTimer;
let voiceStarted;
let voiceState = 'idle';

function resetVoiceControls() {
  clearInterval(voiceTimer); voiceRecording = false; voiceState = 'idle';
  byId('voice-draft').querySelectorAll('audio').forEach(audio => { audio.pause(); audio.removeAttribute('src'); audio.load(); });
  byId('voice-draft').replaceChildren();
  byId('voice-panel').hidden = true;
  byId('voice-cancel').disabled = false;
  voiceRecord.disabled = !selectedId; setFunctionalIcon(voiceRecord, 'microphone');
  voiceRecord.title = 'Enregistrer un message vocal';
  voiceRecord.setAttribute('aria-label', 'Enregistrer un message vocal');
  attach.disabled = !selectedId; videoRecord.disabled = !selectedId;
}

function toggleVoiceRecording() {
  if (voiceState === 'recording') {
    voiceState = 'stopping'; voiceRecord.disabled = true; clearInterval(voiceTimer);
    window.chatflow.stopVoiceRecording(); return;
  }
  if (!selectedId || attachmentBusy || voiceState !== 'idle') return;
  voiceState = 'starting'; voiceRecord.disabled = true;
  byId('voice-panel').hidden = false;
  byId('voice-duration').textContent = 'Ouverture du microphone…';
  byId('voice-send').disabled = true;
  attach.disabled = true; videoRecord.disabled = true;
  try { window.chatflow.startVoiceRecording(String(selectedId)); }
  catch (error) { resetVoiceControls(); showStatus(String(error.message || error), 'error'); }
}

window.voiceRecordingStarted = function () {
  voiceState = 'recording'; voiceRecording = true; voiceStarted = Date.now();
  voiceRecord.disabled = false; setFunctionalIcon(voiceRecord, 'stop');
  voiceRecord.title = 'Arrêter l’enregistrement';
  voiceRecord.setAttribute('aria-label', 'Arrêter l’enregistrement');
  byId('voice-duration').textContent = '0:00';
  voiceTimer = setInterval(() => {
    const seconds = Math.floor((Date.now() - voiceStarted) / 1000);
    byId('voice-duration').textContent = Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0');
  }, 250);
};

window.voiceRecordingReady = function (seconds, uri) {
  byId('voice-draft').replaceChildren(voiceCard('draft', uri, Number(seconds)));
  clearInterval(voiceTimer); voiceRecording = false; voiceState = 'ready'; voiceRecord.disabled = true;
  byId('voice-duration').textContent = Number(seconds).toFixed(1) + ' s';
  byId('voice-send').disabled = false;
};

window.voiceRecordingCancelled = resetVoiceControls;

async function toggleVideoRecording() {
  if (videoRecording) { videoRecorder?.stop(); videoRecord.disabled = true; videoRecord.textContent = '…'; return; }
  if (!selectedId || attachmentBusy) return;
  if (!navigator.mediaDevices?.getUserMedia || !window.MediaRecorder) { videoAttachment.click(); return; }
  try {
    videoStream = await navigator.mediaDevices.getUserMedia({video:true, audio:true});
    const mime = ['video/webm;codecs=vp9,opus','video/webm;codecs=vp8,opus','video/webm']
      .find(type => MediaRecorder.isTypeSupported(type));
    videoRecorder = new MediaRecorder(videoStream, mime ? {mimeType:mime} : undefined);
    videoChunks = [];
    videoRecorder.ondataavailable = e => { if (e.data?.size) videoChunks.push(e.data); };
    videoRecorder.onerror = () => { showStatus('Erreur pendant l’enregistrement vidéo.', 'error'); stopVideoTracks(); videoRecording=false; videoRecord.textContent='▣'; videoRecord.disabled=!selectedId; };
    videoRecorder.onstop = () => {
      const blob = new Blob(videoChunks, {type:videoRecorder.mimeType || 'video/webm'});
      stopVideoTracks(); videoRecording=false; videoRecord.textContent='▣'; videoRecord.title='Enregistrer un message vidéo'; videoRecord.disabled=!selectedId;
      if (!blob.size) { showStatus('Enregistrement vidéo vide.', 'error'); return; }
      if (blob.size > MAX_ATTACHMENT_SIZE) { showStatus('Vidéo trop volumineuse (12 Mo maximum).', 'error'); return; }
      const ext = blob.type.includes('mp4') ? 'mp4' : 'webm';
      startAttachmentUpload({conversationId:String(selectedId), file:new File([blob], 'message-video-'+Date.now()+'.'+ext, {type:blob.type})});
    };
    videoRecorder.start(); videoRecording=true; videoRecord.textContent='■'; videoRecord.title='Arrêter et envoyer la vidéo';
    showStatus('Enregistrement vidéo en cours… Appuyez de nouveau pour envoyer.', 'info');
  } catch (error) { stopVideoTracks(); showStatus('Accès à la caméra ou au microphone refusé/indisponible.', 'error'); }
}

function stopVideoTracks() { videoStream?.getTracks().forEach(track=>track.stop()); videoStream=null; }

function isVoiceFilename(name) { return /^message-vocal-[0-9]+\.(wav|webm|ogg|m4a)$/i.test(name || ''); }

function audioTime(seconds) {
  if (!Number.isFinite(seconds)) return '--:--';
  return Math.floor(seconds / 60) + ':' + String(Math.floor(seconds % 60)).padStart(2, '0');
}

function voiceIcon(paused) {
  const icon = downloadIcon();
  icon.querySelector('path').setAttribute('d', paused ? 'M8 5l11 7-11 7z' : 'M8 5v14M16 5v14');
  return icon;
}

function stopVoicePlayback() {
  if (voiceObserver) voiceObserver.disconnect();
  document.querySelectorAll('.voice-card audio').forEach(audio => { audio.pause(); audio.removeAttribute('src'); audio.load(); });
  audioPreviews.clear(); audioPending.clear();
}

let voiceObserver;

function voiceCard(id, uri, seconds) {
  const card = element('div', 'voice-card'); card.dataset.voiceId = id;
  const audio = element('audio'); audio.hidden = true; audio.preload = 'metadata';
  if (id !== 'draft') audio.dataset.attachmentId = id;
  const play = element('button', 'voice-play'); play.type = 'button'; play.id = 'voice-play-' + id;
  play.setAttribute('aria-label', 'Lire le message vocal'); play.append(voiceIcon(true));
  const details = element('div', 'voice-details');
  const progress = element('input', 'voice-progress'); progress.type = 'range';
  progress.min = '0'; progress.max = '100'; progress.value = '0'; progress.step = '0.1';
  progress.disabled = true; progress.setAttribute('aria-label', 'Position du message vocal');
  const times = element('span', 'voice-times', '0:00 / ' + audioTime(seconds));
  const state = element('span', 'voice-state', 'Chargement…'); state.setAttribute('role', 'status');
  details.append(element('span', 'voice-title', 'Message vocal'), progress, times, state);
  card.append(play, details, audio);
  let pendingPlay = false;
  let completed = false;
  const update = () => {
    progress.value = Number.isFinite(audio.duration) && audio.duration > 0 ? String(audio.currentTime / audio.duration * 100) : '0';
    progress.disabled = !Number.isFinite(audio.duration);
    times.textContent = audioTime(audio.currentTime) + ' / ' + audioTime(audio.duration);
    play.replaceChildren(voiceIcon(audio.paused || audio.ended));
    play.setAttribute('aria-label', (audio.paused || audio.ended) ? 'Lire le message vocal' : 'Mettre en pause');
  };
  const fail = () => { pendingPlay = false; state.textContent = 'Lecture impossible — réessayer'; play.disabled = false; update(); };
  const start = () => {
    document.querySelectorAll('audio').forEach(other => { if (other !== audio) other.pause(); });
    pendingPlay = false;
    completed = false;
    const promise = audio.play(); if (promise) promise.catch(fail);
  };
  const load = () => {
    if (id === 'draft') { audio.load(); return; }
    if (audio.getAttribute('src') && !audio.error) return;
    if (!audioPending.has(id)) {
      state.textContent = 'Chargement…'; audioPending.add(id); window.chatflow.previewAttachment(id);
    }
  };
  play.addEventListener('click', () => {
    if (audio.error || !audio.getAttribute('src')) { pendingPlay = true; audio.pause(); load(); return; }
    if (audio.ended) { audio.currentTime = 0; start(); return; }
    if (!audio.paused) { audio.pause(); return; }
    start();
  });
  audio.addEventListener('loadedmetadata', () => { state.textContent = completed ? 'Terminé' : 'Prêt'; update(); if (pendingPlay) start(); });
  audio.addEventListener('play', () => { state.textContent = 'Lecture'; update(); });
  audio.addEventListener('pause', () => { state.textContent = completed || audio.ended ? 'Terminé' : 'Pause'; update(); });
  audio.addEventListener('ended', () => {
    // Reset the native WebView decoder as well as the controls before replay.
    pendingPlay = false;
    completed = true;
    audio.pause();
    audio.currentTime = 0;
    audio.load();
    state.textContent = 'Terminé';
    update();
  });
  audio.addEventListener('timeupdate', update);
  audio.addEventListener('error', fail);
  card.addEventListener('voice-load-error', fail);
  progress.addEventListener('input', () => {
    if (Number.isFinite(audio.duration)) { audio.currentTime = Number(progress.value) / 100 * audio.duration; update(); }
  });
  if (uri) audio.src = uri;
  else {
    card.addEventListener('voice-visible', load, { once: true });
    if (!voiceObserver && typeof IntersectionObserver !== 'undefined') {
      voiceObserver = new IntersectionObserver(entries => entries.forEach(entry => {
        if (entry.isIntersecting && entry.target.isConnected) {
          voiceObserver.unobserve(entry.target); entry.target.dispatchEvent(new Event('voice-visible'));
        }
      }), { root: byId('history'), rootMargin: '150px' });
    }
    setTimeout(() => { if (card.isConnected) { if (voiceObserver) voiceObserver.observe(card); else load(); } }, 0);
  }
  return card;
}

const audioPreviews = new Map();
const audioPending = new Set();

function trimAudioPreviews() {
  // A rendered player owns its file, including while paused or awaiting replay.
  const inUse = new Set(Array.from(document.querySelectorAll('audio[src]')).map(player => player.getAttribute('src')));
  const unused = Array.from(audioPreviews).filter(([, uri]) => !inUse.has(uri));
  while (unused.length > 8) {
    const [id, uri] = unused.shift();
    audioPreviews.delete(id);
    window.chatflow.releaseAudioPreview(uri);
  }
}

window.audioPreviewFailed = function (id) {
  audioPending.delete(String(id));
  document.querySelectorAll('.voice-card').forEach(card => { if (card.dataset.voiceId === String(id)) card.dispatchEvent(new Event('voice-load-error')); });
};

window.showAudioAttachment = function (blobId, mime, uri) {
  audioPending.delete(String(blobId));
  if (!uri) return;
  const previous = audioPreviews.get(String(blobId));
  if (previous && previous !== uri) window.chatflow.releaseAudioPreview(previous);
  audioPreviews.set(String(blobId), uri);
  document.querySelectorAll('audio[data-attachment-id]').forEach(player => {
    if (player.dataset.attachmentId === String(blobId) && player.getAttribute('src') !== uri) player.src = uri;
  });
  trimAudioPreviews();
};

window.nativeVoiceRecordingFailed = function (message) {
  resetVoiceControls();
  voiceRecording = false;
  setFunctionalIcon(voiceRecord, 'microphone');
  voiceRecord.title = 'Enregistrer un message vocal';
  voiceRecord.disabled = !selectedId;
  showStatus(message || 'Échec de l’enregistrement vocal.', 'error');
};

window.nativeVoiceRecordingSending = function () {
  resetVoiceControls();
  attachmentBusy = true;
  failedAttachment = null;
  renderStagedFile();
  attach.disabled = true;
  voiceRecord.disabled = true;
  videoRecord.disabled = true;
  showStatus('Envoi du message vocal…', 'info');
};

window.nativeVoiceRecordingFinished = function (message) {
  voiceRecording = false;
  setFunctionalIcon(voiceRecord, 'microphone');
  voiceRecord.title = 'Enregistrer un message vocal';
  voiceRecord.disabled = !selectedId;
  showStatus(message || 'Message vocal envoyé.', 'success');
};
