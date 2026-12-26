
'use strict';

const byId = id => document.getElementById(id);
const search = byId('search');
const message = byId('message');
const send = byId('send');
const attachment = byId('attachment');
const videoAttachment = byId('video-attachment');
const videoRecord = byId('video-record');
const attach = byId('attach');
const voiceRecord = byId('voice-record');

const drafts = new Map();
const pending = new Set();
// File picked for each conversation, waiting for the user to click Send.
const staged = new Map();
let pdfDraftRevision = 0;
const downloading = new Set();

let attachmentBusy = false;
let failedAttachment = null;
let accountId;
let selectedId;
let conversations = [];
let knownFriends = [];
let imageLightbox;
let imageLightboxImage;
let voiceRecording = false;
let videoRecorder = null;
let videoChunks = [];
let videoStream = null;
let videoRecording = false;

// Conserver un seul contexte audio
let audioContext = null;

// Configuration des pièces jointes
const MAX_ATTACHMENT_SIZE = 12 * 1024 * 1024;

const ALLOWED_EXTENSIONS = [
  'png', 'jpg', 'jpeg', 'gif', 'webp',
  'pdf', 'doc', 'docx', 'txt', 'webm', 'ogg', 'wav', 'm4a', 'mp4', 'mov'
];

// --------------------------------------------------
// SON D'ENVOI
// --------------------------------------------------

function playSendSound() {
  try {
    const AudioContextClass =
        window.AudioContext || window.webkitAudioContext;

    if (!AudioContextClass) {
      console.warn("AudioContext n'est pas disponible.");
      return;
    }

    // Créer le contexte une seule fois
    if (!audioContext) {
      audioContext = new AudioContextClass();
    }

    const play = () => {
      const oscillator = audioContext.createOscillator();
      const gain = audioContext.createGain();

      oscillator.type = "sine";

      oscillator.frequency.setValueAtTime(
          750,
          audioContext.currentTime
      );

      oscillator.frequency.exponentialRampToValueAtTime(
          450,
          audioContext.currentTime + 0.10
      );

      gain.gain.setValueAtTime(
          0.0001,
          audioContext.currentTime
      );

      gain.gain.exponentialRampToValueAtTime(
          0.15,
          audioContext.currentTime + 0.01
      );

      gain.gain.exponentialRampToValueAtTime(
          0.0001,
          audioContext.currentTime + 0.15
      );

      oscillator.connect(gain);
      gain.connect(audioContext.destination);

      oscillator.onended = () => {
        oscillator.disconnect();
        gain.disconnect();
      };

      oscillator.start();
      oscillator.stop(audioContext.currentTime + 0.16);
    };

    if (audioContext.state === "suspended") {
      audioContext.resume().then(play).catch(error => {
        console.error("Erreur audio :", error);
      });
    } else {
      play();
    }

  } catch (error) {
    console.error("Impossible de jouer le son :", error);
  }
}


function element(tag, classes, text) {
  const node = document.createElement(tag);

  if (classes) node.className = classes;
  if (text != null) node.textContent = text;

  return node;
}

function downloadIcon() {
  const namespace = 'http://www.w3.org/2000/svg';
  const icon = document.createElementNS(namespace, 'svg');
  icon.setAttribute('viewBox', '0 0 24 24');
  icon.setAttribute('aria-hidden', 'true');
  const path = document.createElementNS(namespace, 'path');
  path.setAttribute('d', 'M12 3v12m0 0 5-5m-5 5-5-5M5 19h14');
  path.setAttribute('fill', 'none');
  path.setAttribute('stroke', 'currentColor');
  path.setAttribute('stroke-width', '2');
  path.setAttribute('stroke-linecap', 'round');
  path.setAttribute('stroke-linejoin', 'round');
  icon.append(path);
  return icon;
}

function functionalIcon(kind) {
  const paths = {
    microphone: 'M9 5a3 3 0 0 1 6 0v6a3 3 0 0 1-6 0V5 M5 10v1a7 7 0 0 0 14 0v-1 M12 18v4 M8 22h8',
    camera: 'M3 6h12v12H3z M15 10l6-4v12l-6-4',
    phone: 'M6 3l4 4-3 3a15 15 0 0 0 7 7l3-3 4 4-2 3C10 22 2 14 3 5z',
    attachment: 'M8 12l7-7a4 4 0 0 1 6 6L10 22a6 6 0 0 1-8-8L13 3 M5 17L16 6',
    stop: 'M6 6h12v12H6z',
    users: 'M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2 M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8 M20 8v6 M23 11h-6',
    trash: 'M3 6h18 M8 6V4h8v2 M19 6l-1 14H6L5 6 M10 11v5 M14 11v5',
    logout: 'M10 17l5-5-5-5 M15 12H3 M21 3v18'
  };
  const svg = downloadIcon();
  svg.classList.add('functional-icon');
  svg.querySelector('path').setAttribute('d', paths[kind]);
  return svg;
}
function setFunctionalIcon(button, kind) { button.replaceChildren(functionalIcon(kind)); }

function showImagePreview(preview) {
  if (!imageLightbox) {
    imageLightbox = element('dialog', 'image-lightbox');
    imageLightbox.setAttribute('aria-label', 'Aperçu de l’image');
    imageLightboxImage = element('img', 'image-lightbox-image');
    const close = element('button', 'image-lightbox-close', '×');
    close.type = 'button';
    close.setAttribute('aria-label', 'Fermer l’aperçu');
    imageLightbox.append(close, imageLightboxImage);
    close.addEventListener('click', () => imageLightbox.close());
    imageLightbox.addEventListener('click', event => {
      if (event.target === imageLightbox) imageLightbox.close();
    });
    imageLightbox.addEventListener('close', () => {
      imageLightboxImage.removeAttribute('src');
    });
    document.body.append(imageLightbox);
  }

  imageLightboxImage.src = preview.src;
  imageLightboxImage.alt = preview.alt;
  imageLightbox.showModal();
}

function initials(name) {
  return name.trim().split(/\s+/).slice(0, 2)
      .map(word => Array.from(word)[0] || '')
      .join('')
      .toLocaleUpperCase('fr') || '?';
}

function conversationName(conversation) {
  return conversation.displayName || 'Conversation n° ' + conversation.id;
}

// --------------------------------------------------
// IDENTITE
// --------------------------------------------------

function showIdentity(id, name, username) {
  accountId = id;

  byId('account-avatar').textContent = initials(name);
  byId('account-name').textContent = name;
  byId('account-detail').textContent = 'Connecté · @' + username;
}

// --------------------------------------------------
// NOTIFICATIONS
// --------------------------------------------------

let statusTimer;

function showStatus(message, type = 'info', showRetry = false) {
  const status = byId('status');
  clearTimeout(statusTimer);
  const cleanMessage = String(message || '').trim();

  // Ignore noisy transport/presence messages; real call invitations have their own toast.
  if (cleanMessage && /^(connexion|connection).*\b(établi|établie|réussi|réussie)\b/i.test(cleanMessage)) {
    status.hidden = true;
    status.replaceChildren();
    return;
  }

  status.replaceChildren();
  status.hidden = !cleanMessage;
  status.classList.remove('notification-success','notification-error','notification-info','notification-leave');
  if (!cleanMessage) return;

  status.classList.add('notification', `notification-${type}`);
  const icon = element('span','notification-icon',
      type === 'success' ? '✓' : type === 'error' ? '✕' : 'ℹ');
  const text = element('span','notification-text',cleanMessage);
  text.title = cleanMessage;
  status.append(icon,text);

  if (showRetry && failedAttachment) {
    const retry = element('button','notification-retry','Réessayer');
    retry.type = 'button';
    retry.addEventListener('click',retryAttachment);
    status.append(retry);
  }
  const close = element('button','notification-close','×');
  close.type = 'button';
  close.setAttribute('aria-label','Fermer la notification');
  close.addEventListener('click',dismissStatus);
  status.append(close);
  status.hidden = false;
  status.classList.remove('notification-enter');
  void status.offsetWidth;
  status.classList.add('notification-enter');
  statusTimer = setTimeout(dismissStatus,6000);
}

function dismissStatus() {
  const status = byId('status');
  clearTimeout(statusTimer);
  if (status.hidden) return;
  status.classList.remove('notification-enter');
  status.classList.add('notification-leave');
  setTimeout(() => {
    status.hidden = true;
    status.classList.remove('notification-leave');
    status.replaceChildren();
  },220);
}

window.groupCallNotification = function(kind, groupName) {
  const isVideo = String(kind || '').toUpperCase() === 'VIDEO';
  showStatus((isVideo ? 'Appel vidéo' : 'Appel audio') + ' de groupe' +
      (groupName ? ' · ' + groupName : '') + ' : invitation reçue.', 'info');
};

// --------------------------------------------------
// TRANSFERT DES PIECES JOINTES (les fonctions manquaient dans cette version)
// --------------------------------------------------

function stageSelectedFile(file, input) {
  // Clear the input so that the same file can be picked again after being removed.
  input.value = '';
  if (attachmentBusy || voiceState !== 'idle' || videoRecording) return;

  let error = '';
  if (!selectedId) error = 'Sélectionnez une conversation avant de joindre un fichier.';
  else if (!isAllowedFile(file)) error = 'Envoi refusé : format non pris en charge. Choisissez une image, un PDF, DOC, DOCX, TXT, audio ou vidéo.';
  else if (file.size <= 0) error = 'Le fichier est vide.';
  else if (file.size > MAX_ATTACHMENT_SIZE) error = 'Fichier trop volumineux (maximum 12 Mo).';

  if (error) {
    showStatus(error, 'error');
    return;
  }

  discardStagedFile(selectedId);
  staged.set(selectedId, { conversationId: String(selectedId), file });
  showStatus('');
  renderStagedFile();
  if (isStagedPdf(staged.get(selectedId))) previewStagedPdf(staged.get(selectedId));
  message.focus();
}

function isStagedPdf(item) {
  return item && (item.file.type === 'application/pdf' || /\.pdf$/i.test(item.file.name));
}

function previewStagedPdf(item) {
  if (attachmentBusy || item.previewLoading || voiceState !== 'idle' || videoRecording) return;
  const requestId = String(++pdfDraftRevision);
  item.previewId = requestId;
  item.confirmed = false;
  const open = () => {
    if (staged.get(item.conversationId) !== item || selectedId !== item.conversationId) return;
    window.chatflow.previewLocalPdf(item.file.name, item.base64, requestId, message.value);
  };
  if (item.base64) { open(); return; }
  item.previewLoading = true;
  const reader = new FileReader();
  reader.onerror = () => { item.previewLoading = false; showStatus('Impossible de lire ce PDF.', 'error'); };
  reader.onload = () => {
    item.previewLoading = false;
    const result = String(reader.result || '');
    const separator = result.indexOf(',');
    if (separator < 0 || !result.slice(separator + 1)) { showStatus('Impossible de lire ce PDF.', 'error'); return; }
    item.base64 = result.slice(separator + 1);
    open();
  };
  reader.readAsDataURL(item.file);
}

window.confirmStagedPdf = function (requestId, caption) {
  const item = staged.get(selectedId);
  if (!item || item.previewId !== requestId || attachmentBusy || pending.has(selectedId)
      || voiceState !== 'idle' || videoRecording) return;
  item.confirmed = true;
  item.previewId = null; // Consume the confirmation before calling the existing send path.
  message.value = caption;
  byId('composer').dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
};

function discardStagedFile(conversationId) {
  // A removed or replaced file must not come back through the Retry button.
  if (failedAttachment && failedAttachment === staged.get(conversationId)) {
    failedAttachment = null;
    showStatus('');
  }
  staged.delete(conversationId);
}

function renderStagedFile() {
  const panel = byId('staged-file');
  const item = staged.get(selectedId);
  panel.hidden = !item;
  panel.replaceChildren();
  if (!item) return;

  const file = item.file;
  let thumbnail;
  if (String(file.type).startsWith('image/')) {
    thumbnail = element('img', 'staged-file-thumbnail');
    thumbnail.alt = '';
    const reader = new FileReader();
    reader.onload = () => { thumbnail.src = String(reader.result); };
    reader.readAsDataURL(file);
  } else {
    thumbnail = element('span', 'attachment-file-glyph', fileGlyph(file.name, file.type));
  }

  const details = element('div', 'staged-file-details');
  details.append(
      element('strong', 'attachment-file-name', file.name),
      element('span', 'attachment-file-size', formatFileSize(file.size))
  );

  const remove = element('button', 'staged-file-remove', '×');
  remove.type = 'button';
  remove.title = 'Retirer le fichier';
  remove.setAttribute('aria-label', 'Retirer le fichier');
  remove.disabled = attachmentBusy;
  remove.addEventListener('click', () => {
    discardStagedFile(selectedId);
    renderStagedFile();
    message.focus();
  });

  panel.append(thumbnail, details);
  if (isStagedPdf(item)) {
    const preview = element('button', 'contact-action', 'Aperçu');
    preview.type = 'button';
    preview.disabled = attachmentBusy;
    preview.addEventListener('click', () => previewStagedPdf(item));
    panel.append(preview);
  }
  panel.append(remove);
}

function isAllowedFile(file) {
  const extension = String(file.name || '').split('.').pop().toLowerCase();
  return ALLOWED_EXTENSIONS.includes(extension);
}

function startAttachmentUpload(item) {
  if (!item || !item.file || attachmentBusy) return;
  attachmentBusy = true;
  failedAttachment = item;
  attach.disabled = true;
  voiceRecord.disabled = true;
  videoRecord.disabled = true;
  renderStagedFile();
  showStatus('Préparation de « ' + item.file.name + ' »…', 'info');

  const reader = new FileReader();
  reader.onerror = () => {
    attachmentBusy = false;
    attach.disabled = !selectedId;
    voiceRecord.disabled = !selectedId;
    videoRecord.disabled = !selectedId;
    renderStagedFile();
    showStatus('Impossible de lire ce fichier. Réessayez.', 'error', true);
  };
  reader.onload = () => {
    const result = item.base64 ? 'data:;base64,' + item.base64 : String(reader.result || '');
    const separator = result.indexOf(',');
    if (separator < 0) {
      attachmentBusy = false;
      attach.disabled = !selectedId;
      voiceRecord.disabled = !selectedId;
      videoRecord.disabled = !selectedId;
      renderStagedFile();
      showStatus('Format de fichier illisible.', 'error', true);
      return;
    }
    item.base64 = result.slice(separator + 1);
    if (!item.base64 || item.base64.length > 16777216) {
      attachmentBusy = false;
      attach.disabled = !selectedId;
      voiceRecord.disabled = !selectedId;
      videoRecord.disabled = !selectedId;
      renderStagedFile();
      showStatus('Fichier trop volumineux (maximum 12 Mo).', 'error', true);
      return;
    }
    window.chatflow.upload(
        item.conversationId,
        item.file.name,
        item.file.type || 'application/octet-stream',
        item.base64
    );
  };
  if (item.base64) reader.onload();
  else reader.readAsDataURL(item.file);
}

function retryAttachment() {
  if (!failedAttachment || attachmentBusy || voiceState !== 'idle' || videoRecording) return;
  startAttachmentUpload(failedAttachment);
}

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

function dateKey(date) {
  return date.toLocaleDateString('fr-FR');
}

function dayLabel(date) {
  const today = new Date();

  if (dateKey(date) === dateKey(today)) {
    return 'Aujourd’hui';
  }

  today.setDate(today.getDate() - 1);

  if (dateKey(date) === dateKey(today)) {
    return 'Hier';
  }

  return date.toLocaleDateString('fr-FR', {
    day: 'numeric',
    month: 'short',
    year: 'numeric'
  });
}

function timeLabel(date) {
  return date.toLocaleTimeString('fr-FR', {
    hour: '2-digit',
    minute: '2-digit'
  });
}

// --------------------------------------------------
// CONVERSATIONS
// --------------------------------------------------

function formatFileSize(bytes) {
  const size = Number(bytes || 0);
  if (!Number.isFinite(size) || size <= 0) return 'Taille inconnue';
  if (size < 1024) return size + ' octets';
  if (size < 1024 * 1024) return (size / 1024).toFixed(1) + ' Ko';
  return (size / (1024 * 1024)).toFixed(1) + ' Mo';
}

function fileGlyph(filename, contentType) {
  const type = String(contentType || '').toLowerCase();
  const ext = String(filename || '').split('.').pop().toLowerCase();
  if (type.includes('pdf') || ext === 'pdf') return 'PDF';
  if (['doc', 'docx'].includes(ext)) return 'DOC';
  if (['xls', 'xlsx', 'csv'].includes(ext)) return 'XLS';
  if (['zip', 'rar', '7z'].includes(ext)) return 'ZIP';
  if (['txt', 'md'].includes(ext)) return 'TXT';
  return 'FILE';
}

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

function renderConversations() {
  const list = byId('conversations');
  const focusedId = document.activeElement.dataset.conversation;

  list.textContent = '';

  if (!conversations.length) {
    list.append(
        element('li', 'text-sm text-muted',
            'Aucune conversation pour le moment.')
    );
    return;
  }

  for (const conversation of conversations) {
    const active = conversation.id === selectedId;
    const name = conversationName(conversation);
    const date = new Date(conversation.lastActivity);

    const row = element('li');
    const button = element('button', 'conversation-row');

    button.type = 'button';
    button.dataset.conversation = conversation.id;

    if (active) {
      button.setAttribute('aria-current', 'true');
    }

    button.addEventListener('click', () =>
        window.chatflow.select(conversation.id)
    );

    const description = element('span', 'min-w-0 flex-1');

    description.append(
        element('span',
            'block truncate text-[13px] font-semibold',
            name
        ),
        element('span',
            'block truncate text-[11px] text-muted',
            isVoiceFilename(conversation.lastMessage) ? 'Message vocal' : (conversation.lastMessage || 'Démarrer la discussion')
        )
    );

    const metadata = element(
        'span',
        'flex shrink-0 flex-col items-end gap-0.5 text-[10px] text-muted'
    );

    if (conversation.lastActivity) {
      metadata.append(
          element(
              'span',
              '',
              dateKey(date) === dateKey(new Date())
                  ? timeLabel(date)
                  : dayLabel(date)
          )
      );
    }

    if (!active && Number(conversation.unreadCount) > 0) {
      const badge = element(
          'span',
          'rounded-full bg-action px-1.5 text-white',
          conversation.unreadCount
      );

      badge.setAttribute(
          'aria-label',
          conversation.unreadCount + ' messages non lus'
      );

      metadata.append(badge);
    }

    button.append(
        element(
            'span',
            'avatar conversation-avatar h-[34px] w-[34px]',
            initials(name)
        ),
        description,
        metadata
    );

    row.append(button);
    list.append(row);

    if (focusedId === String(conversation.id)) {
      button.focus();
    }
  }
}

function renderGroups() {
  const list = byId('groups');
  if (!list) return;
  list.replaceChildren();
  const groups = conversations.filter(item => String(item.nature || '').toUpperCase() === 'GROUPE');
  if (!groups.length) {
    list.append(element('li', 'px-2 py-2 text-xs text-muted', 'Aucun groupe pour le moment.'));
    return;
  }
  for (const group of groups) {
    const item = element('li', 'mb-1');
    const button = element('button', 'conversation-row w-full');
    button.type = 'button';
    button.dataset.conversation = group.id;
    if (String(group.id) === String(selectedId)) button.setAttribute('aria-current', 'true');
    const groupAvatar = element('span', 'avatar conversation-avatar h-[32px] w-[32px]');
    groupAvatar.append(functionalIcon('users'));
    button.append(
      groupAvatar,
      element('span', 'min-w-0 flex-1 truncate text-left text-[13px] font-semibold', conversationName(group)),
      element('span', 'text-[10px] text-muted', 'Groupe')
    );
    button.addEventListener('click', () => window.chatflow.select(group.id));
    item.append(button);
    list.append(item);
  }
}

function updateConversations(payload) {
  conversations = JSON.parse(payload);
  renderGroups();

  const current = conversations.find(
      conversation => conversation.id === selectedId
  );

  if (current) {
    showContact(
        conversationName(current),
        current.username,
        current.status
    );
  }

  renderConversations();
}

function showContact(name, username, status) {
  const avatar = byId('contact-avatar');
  const detail = byId('contact-detail');

  avatar.hidden = false;
  avatar.textContent = initials(name);

  byId('contact-name').textContent = name;

  detail.classList.toggle(
      'text-success',
      status === 'EN_LIGNE'
  );

  detail.textContent =
      status === 'EN_LIGNE' ? '●  En ligne' :
          status === 'HORS_LIGNE' ? 'Hors ligne' :
              username ? '@' + username : '';
  const selectedConversation = conversations.find(item => String(item.id) === String(selectedId));
  const isGroup = selectedConversation && String(selectedConversation.nature).toUpperCase() === 'GROUPE';
  byId('audio-call').hidden = Boolean(isGroup);
  byId('video-call').hidden = Boolean(isGroup);
  byId('group-audio-call').hidden = !isGroup;
  byId('group-video-call').hidden = !isGroup;
  byId('audio-call').disabled = isGroup || status !== 'EN_LIGNE';
  byId('video-call').disabled = isGroup || status !== 'EN_LIGNE';
  byId('group-audio-call').disabled = !isGroup;
  byId('group-video-call').disabled = !isGroup;
  byId('manage-group').hidden = !isGroup;
  byId('manage-group').disabled = !isGroup;
}

function selectConversation(id, name, username, status) {
  if (id !== selectedId) {
    if (voiceObserver) voiceObserver.disconnect();
    document.querySelectorAll('#messages audio').forEach(audio => audio.pause());
  }
  if (voiceState !== 'idle' && id !== selectedId) { window.chatflow.cancelVoiceRecording(); resetVoiceControls(); }
  if (selectedId !== id) {
    if (selectedId) {
      drafts.set(selectedId, message.value);
    }

    selectedId = id;
    renderGroups();

    message.value = drafts.get(id) || '';
    message.disabled = false;
    attach.disabled = attachmentBusy || voiceState !== 'idle';
    voiceRecord.disabled = attachmentBusy;
    videoRecord.disabled = attachmentBusy || voiceState !== 'idle';
    send.disabled = pending.has(id);
    renderStagedFile();

    byId('messages').replaceChildren(
        element(
            'p',
            'text-center text-sm text-muted',
            'Chargement…'
        )
    );
  }

  showContact(name, username, status);
  renderConversations();
}

// --------------------------------------------------
// HISTORIQUE DES APPELS
// --------------------------------------------------

function callDuration(totalSeconds) {
  const pad = value => String(value).padStart(2, '0');
  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor(totalSeconds / 60) % 60;
  const time = pad(minutes) + ':' + pad(totalSeconds % 60);
  return hours ? hours + ':' + time : time;
}

function callLabel(call, mine) {
  const video = call.callType === 'VIDEO';
  const kind = video ? 'vidéo' : 'audio';
  const icon = video ? '🎥 ' : '📞 ';
  if (call.status === 'MISSED') {
    return icon + 'Appel ' + kind + (mine ? ' sans réponse' : ' manqué');
  }
  if (call.status === 'REJECTED') {
    return icon + 'Appel ' + kind + ' refusé';
  }
  return icon + 'Appel ' + kind + ' · ' + callDuration(call.durationSeconds);
}

// --------------------------------------------------
// AFFICHAGE DES MESSAGES
// --------------------------------------------------

let pdfObserver;

function schedulePdfPreview(button, id) {
  // Only fetch cards near the visible history, so a long conversation cannot flood the queue.
  if (!pdfObserver && typeof IntersectionObserver !== 'undefined') {
    const observer = new IntersectionObserver(entries => {
      entries.forEach(entry => {
        if (!entry.isIntersecting || !entry.target.isConnected) return;
        observer.unobserve(entry.target);
        window.chatflow.previewPdf(entry.target.dataset.pdfId);
      });
    }, { root: byId('history'), rootMargin: '200px' });
    pdfObserver = observer;
  }
  setTimeout(() => {
    if (!button.isConnected) return;
    if (pdfObserver) pdfObserver.observe(button);
    else window.chatflow.previewPdf(id);
  }, 0);
}

function showMessages(id, payload) {
  if (id !== selectedId) return;
  if (pdfObserver) { pdfObserver.disconnect(); pdfObserver = null; }
  const rows = JSON.parse(payload).sort((a, b) => {
    return new Date(a.sentAt).getTime() -
        new Date(b.sentAt).getTime();
  });
  const history = byId('history');
  const list = byId('messages');
  const previousHeight = history.scrollHeight;

  const atBottom =
      previousHeight - history.scrollTop - history.clientHeight < 40;

  const previousTop = history.scrollTop;

  const keptVoices = new Map(Array.from(list.querySelectorAll('.voice-card[data-voice-id]')).map(card => [card.dataset.voiceId, card]));
  const playingVoices = Array.from(list.querySelectorAll('.voice-card audio')).filter(audio => !audio.paused && !audio.ended);
  list.textContent = '';

  if (!rows.length) {
    list.append(
        element(
            'p',
            'text-center text-sm text-muted',
            'Aucun message pour le moment.'
        )
    );
    return;
  }

  let previousDay;

  for (const entry of rows) {
    const mine = entry.senderId === accountId;
    const date = new Date(entry.sentAt);
    const day = dateKey(date);

    if (day !== previousDay) {
      list.append(
          element(
              'p',
              'text-center text-[11px] font-semibold text-muted',
              dayLabel(date)
          )
      );

      previousDay = day;
    }

    const line = element('div', mine ? 'message-line justify-end' : 'message-line');
    if (!mine) {
      const avatar = element(
          'span',
          'avatar h-[25px] w-[25px] text-xs',
          initials(entry.displayName || entry.username)
      );

      avatar.title = entry.displayName || entry.username;
      line.append(avatar);
    }
    let sideAction = null;

    const bubble = element(
        'div',
        mine ? 'message-bubble message-sent' : 'message-bubble'
    );

    if (entry.call) {
      bubble.append(element('p', 'whitespace-pre-wrap', callLabel(entry.call, mine)));
    } else if (entry.attachment) {
      const file = entry.attachment;
      const isAudio = String(file.contentType || '').startsWith('audio/');
      const isImage = String(file.contentType || '').startsWith('image/')
        && Number(file.byteSize || 0) <= 4 * 1024 * 1024;
      const isVideo = String(file.contentType || '').startsWith('video/');

      const download = element('button', isImage ? 'attachment-download-overlay' : 'attachment-download');
      download.type = 'button';
      download.setAttribute('aria-label', 'Télécharger ' + file.filename);
      download.title = 'Télécharger';
      download.disabled = downloading.has(String(file.id));
      download.append(downloadIcon());
      download.dataset.downloadId = String(file.id);
      download.addEventListener('click', () => {
        const blobId = String(file.id);
        if (downloading.has(blobId)) return;
        downloading.add(blobId);
        download.disabled = true;
        window.chatflow.downloadAttachment(blobId);
      });

      if (isAudio && isVoiceFilename(file.filename)) {
        const id = String(file.id);
        bubble.append(keptVoices.get(id) || voiceCard(id, audioPreviews.get(id)));
      } else if (isAudio) {
        const player = element('audio', 'w-full');
        player.controls = true;
        player.preload = 'metadata';
        player.dataset.attachmentId = String(file.id);
        player.setAttribute('aria-label', 'Message vocal');
        const duration = element('span', 'text-xs text-muted', 'Audio');
        player.addEventListener('loadedmetadata', () => {
          if (Number.isFinite(player.duration)) duration.textContent = Math.floor(player.duration / 60) + ':' + String(Math.floor(player.duration % 60)).padStart(2, '0');
        });
        bubble.append(player, duration, download);
        const cached = audioPreviews.get(String(file.id));
        if (cached) player.src = cached;
        else if (!audioPending.has(String(file.id))) { audioPending.add(String(file.id)); window.chatflow.previewAttachment(String(file.id)); }
      } else if (isVideo) {
        const player = element('video', 'w-full rounded-lg');
        player.controls = true; player.preload = 'metadata'; player.playsInline = true;
        player.dataset.videoAttachmentId = String(file.id);
        player.setAttribute('aria-label', 'Message vidéo');
        bubble.append(player, download);
        window.chatflow.previewAttachment(String(file.id));
      } else if (isImage) {
        const frame = element('div', 'message-image-frame');
        const previewButton = element('button', 'message-image-button');
        previewButton.type = 'button';
        previewButton.setAttribute('aria-label', 'Afficher l’image en grand : ' + file.filename);
        const preview = element('img', 'message-image-preview');
        preview.dataset.attachmentId = String(file.id);
        preview.alt = file.filename;
        previewButton.append(preview);
        previewButton.addEventListener('click', () => showImagePreview(preview));
        frame.append(previewButton, download);
        bubble.append(frame);
        window.chatflow.previewAttachment(String(file.id));
      } else {
        // Documents and other files get a visible card with a download action.
        const card = element('div', 'attachment-file-card');
        const details = element('div', 'attachment-file-details');
        const glyph = element('span', 'attachment-file-glyph', fileGlyph(file.filename, file.contentType));
        const meta = element('div', 'attachment-file-meta');
        const filename = element('strong', 'attachment-file-name');
        filename.title = file.filename || 'Fichier joint';
        const name = file.filename || 'Fichier joint';
        const dot = name.lastIndexOf('.');
        filename.append(element('span', 'attachment-file-stem', dot > 0 ? name.slice(0, dot) : name));
        if (dot > 0) filename.append(element('span', 'attachment-file-extension', name.slice(dot)));
        meta.append(filename);
        meta.append(element('span', 'attachment-file-size', formatFileSize(file.byteSize)));
        details.append(glyph, meta);
        download.className = 'attachment-download attachment-file-download';

        card.append(details, download);
        const isPdf = String(file.contentType || '').toLowerCase() === 'application/pdf'
          || /\.pdf$/i.test(file.filename || '');
        if (isPdf) {
          card.classList.add('attachment-pdf-card');
          const thumbnail = element('button', 'pdf-thumbnail', 'Aperçu PDF en cours…');
          thumbnail.type = 'button';
          thumbnail.disabled = true;
          thumbnail.dataset.pdfId = String(file.id);
          thumbnail.title = 'Consulter le document';
          thumbnail.setAttribute('aria-label', 'Consulter ' + name);
          thumbnail.addEventListener('click', () => window.chatflow.openPdf(String(file.id)));
          const footer = element('div', 'attachment-pdf-footer');
          footer.append(details, download);
          card.replaceChildren(thumbnail, footer);
          const summary = meta.querySelector('.attachment-file-size');
          summary.dataset.pdfSummary = String(file.id);
          summary.dataset.size = formatFileSize(file.byteSize);
          summary.textContent = summary.dataset.size + ' · PDF';
          if (Number(file.byteSize || 0) <= 12 * 1024 * 1024) {
            schedulePdfPreview(thumbnail, String(file.id));
          } else {
            thumbnail.textContent = 'PDF trop volumineux pour un aperçu';
            thumbnail.hidden = true;
          }
        }
        bubble.append(card);
      }

    } else {
      bubble.append(
          element(
              'p',
              'whitespace-pre-wrap',
              entry.content || ''
          )
      );
    }

    bubble.append(
        element(
            'p',
            mine ? 'text-[10px] text-white' : 'text-[10px] text-muted',
            timeLabel(date)
        )
    );

    line.append(bubble);
    if (sideAction) line.append(sideAction);
    list.append(line);
  }

  keptVoices.forEach(card => {
    if (!card.isConnected) {
      const audio = card.querySelector('audio');
      audio.pause(); audio.removeAttribute('src'); audio.load();
    }
  });
  playingVoices.forEach(audio => {
    if (audio.isConnected && audio.paused) {
      const playback = audio.play();
      if (playback) playback.catch(() => audio.dispatchEvent(new Event('error')));
    }
  });
  trimAudioPreviews();
  history.scrollTop = atBottom
      ? history.scrollHeight
      : previousTop;
}

function action(label, handler, disabled = false) {
  const button = element('button', 'contact-action', label);

  button.type = 'button';
  button.disabled = disabled;
  button.addEventListener('click', handler);

  return button;
}

function renderPeople(listId, people, empty, buttons) {
  const list = byId(listId);

  list.textContent = '';

  if (!people.length) {
    list.append(
        element('li', 'py-2 text-xs text-muted', empty)
    );
  }

  for (const person of people) {
    const row = element('li', 'border-b border-line py-2');

    const description = element(
        'p',
        'break-words text-[13px] font-semibold',
        person.displayName
    );

    const username = element(
        'p',
        'break-words text-[11px] text-muted',
        '@' + person.username
    );

    const actions = element('div', 'mt-1 flex flex-wrap gap-2');

    actions.append(...buttons(person));

    row.append(description, username, actions);
    list.append(row);
  }
}

function messageContact(person) {
  return action('Message', () =>
      window.chatflow.openDirect(
          person.id,
          person.displayName,
          person.username,
          person.status || ''
      )
  );
}

function showSearch(payload) {
  byId('conversations').hidden = true;
  byId('conversations').classList.remove('flex');

  byId('people').hidden = false;

  renderPeople(
      'search-results',
      JSON.parse(payload),
      'Aucun compte trouvé.',
      person => [
        messageContact(person),

        action(
            'Ajouter',
            () => window.chatflow.changeContact('add', person.id),
            person.isFriend || Boolean(person.pendingStatus)
        )
      ]
  );
}

function renderGroupContactChoices() {
  const container = byId('group-contact-options');
  container.textContent = '';
  if (!knownFriends.length) {
    container.append(element('p', 'text-xs text-muted', 'Aucun contact existant. Ajoutez d’abord des contacts.'));
    return;
  }
  for (const person of knownFriends) {
    const label = element('label', 'flex items-center gap-2 border-b border-line py-2 text-[13px]');
    const checkbox = document.createElement('input');
    checkbox.type = 'checkbox';
    checkbox.value = String(person.id);
    checkbox.className = 'h-4 w-4';
    const name = element('span', 'font-semibold', person.displayName || person.username);
    const phone = element('span', 'ml-auto text-xs text-muted', person.phone || '');
    label.append(checkbox, name, phone);
    container.append(label);
  }
}

function showContacts(friends, requests) {
  knownFriends = JSON.parse(friends);
  renderPeople(
      'friends',
      knownFriends,
      'Aucun contact.',
      person => [
        messageContact(person),

        action(
            'Retirer',
            () => window.chatflow.changeContact('remove', person.id)
        )
      ]
  );

  renderPeople(
      'requests',
      JSON.parse(requests),
      'Aucune demande en attente.',
      person => [
        action(
            'Accepter',
            () => window.chatflow.changeContact('accept', person.requestId)
        ),

        action(
            'Refuser',
            () => window.chatflow.changeContact('decline', person.requestId)
        )
      ]
  );
}

function clearSearch() {
  search.value = '';
  byId('people').hidden = true;
  byId('conversations').hidden = false;
  byId('conversations').classList.add('flex');
}

function messageFinished(id, body, successful) {
  pending.delete(id);
  if (successful && (drafts.get(id) || '').trim() === body) drafts.delete(id);
  if (id !== selectedId) return;
  send.disabled = false;
  if (successful && message.value.trim() === body) message.value = '';
}

window.chatflowReady = function () {
  [['attach', 'attachment'], ['voice-record', 'microphone'], ['video-record', 'camera'],
    ['audio-call', 'phone'], ['video-call', 'camera'], ['group-audio-call', 'phone'],
    ['group-video-call', 'camera'], ['manage-group', 'users']]
      .forEach(([id, kind]) => setFunctionalIcon(byId(id), kind));
  voiceRecord.addEventListener('click', toggleVoiceRecording);
  byId('voice-cancel').addEventListener('click', () => { window.chatflow.cancelVoiceRecording(); resetVoiceControls(); });
  byId('voice-send').addEventListener('click', () => { byId('voice-send').disabled = true; byId('voice-cancel').disabled = true; voiceState = 'sending'; byId('voice-draft').querySelectorAll('audio').forEach(audio => audio.pause()); window.chatflow.sendVoiceRecording(); });
  byId('search-form').addEventListener('submit', event => {
    event.preventDefault();
    window.chatflow.search(search.value.trim(), false);
  });
  byId('clear-search').addEventListener('click', () => {
    window.chatflow.cancelSearch();
    clearSearch();
    search.focus();
  });

  // Envoi d'un message
  byId('composer').addEventListener('submit', event => {
    event.preventDefault();

    const body = message.value.trim();
    const file = attachmentBusy || voiceState !== 'idle' || videoRecording ? undefined : staged.get(selectedId);

    if (!selectedId || (!body && !file) || pending.has(selectedId)) {
      return;
    }

    if (isStagedPdf(file) && !file.confirmed) { previewStagedPdf(file); return; }

    // Jouer le petit son d'envoi
    playSendSound();

    // The text goes first, then the file.
    if (body) {
      pending.add(selectedId);
      send.disabled = true;
      window.chatflow.send(body);
    }
    if (file) startAttachmentUpload(file);
  });

  // Pick a file; it is only uploaded when the user clicks Send.
  attach.addEventListener('click', () => {
    if (!selectedId || attachmentBusy) return;
    attachment.click();
  });

  attachment.addEventListener('change', () => {
    const file = attachment.files && attachment.files[0];
    if (!file) return;
    stageSelectedFile(file, attachment);
  });

  videoAttachment.addEventListener('change', () => {
    const file = videoAttachment.files && videoAttachment.files[0];
    if (!file) return;
    stageSelectedFile(file, videoAttachment);
  });

  byId('audio-call').addEventListener('click', () => window.chatflow.startCall('AUDIO'));
  byId('video-call').addEventListener('click', () => window.chatflow.startCall('VIDEO'));
  byId('group-audio-call').addEventListener('click', () => window.chatflow.startGroupCall('AUDIO'));
  byId('group-video-call').addEventListener('click', () => window.chatflow.startGroupCall('VIDEO'));
  const createDialog = byId('create-group-dialog');
  byId('new-group').addEventListener('click', () => {
    renderGroupContactChoices();
    createDialog.showModal();
  });
  byId('cancel-create-group').addEventListener('click', () => createDialog.close());
  byId('close-create-group').addEventListener('click', () => createDialog.close());
  byId('create-group-form').addEventListener('submit', event => {
    event.preventDefault();
    const name = byId('group-name').value.trim();
    const selected = [...byId('group-contact-options').querySelectorAll('input[type=checkbox]:checked')].map(input => input.value);
    if (!name) return;
    if (!selected.length) { showStatus('Sélectionnez au moins un contact.', 'error'); return; }
    window.chatflow.createGroup(name, selected.join(','));
    createDialog.close(); byId('create-group-form').reset();
  });
  const addMemberDialog = byId('add-group-member-dialog');
  const manageDialog = byId('manage-group-dialog');
  const openGroupInfo = () => {
    if (!selectedId) return;
    const current = conversations.find(item => String(item.id) === String(selectedId));
    if (!current || String(current.nature || '').toUpperCase() !== 'GROUPE') return;
    byId('edit-group-name').value = conversationName(current);
    byId('group-info-name').textContent = conversationName(current);
    manageDialog.showModal();
    window.chatflow.loadGroupMembers(String(selectedId));
  };
  byId('manage-group').addEventListener('click', openGroupInfo);
  // WhatsApp-like group information: clicking the group avatar or title opens details.
  for (const trigger of [byId('contact-avatar'), byId('contact-name')]) {
    trigger.addEventListener('click', openGroupInfo);
    trigger.addEventListener('keydown', event => {
      if (event.key === 'Enter' || event.key === ' ') {
        event.preventDefault();
        openGroupInfo();
      }
    });
  }
  byId('close-manage-group').addEventListener('click', () => manageDialog.close());
  byId('done-manage-group').addEventListener('click', () => manageDialog.close());
  byId('open-add-group-member').addEventListener('click', () => { manageDialog.close(); addMemberDialog.showModal(); byId('search-group-contact').value=''; byId('add-group-contact-list').replaceChildren(element('p','text-sm text-muted','Chargement des contacts…')); window.chatflow.loadGroupContacts(String(selectedId)); });
  byId('leave-group').addEventListener('click', () => {
    if (!selectedId || !confirm('Voulez-vous vraiment quitter ce groupe ?')) return;
    window.chatflow.removeGroupMember(String(selectedId), String(accountId));
    manageDialog.close();
  });
  byId('cancel-add-group-member').addEventListener('click', () => addMemberDialog.close());
  byId('close-add-group-member').addEventListener('click', () => addMemberDialog.close());
  byId('search-group-contact').addEventListener('input', () => filterGroupContactChoices());
  byId('save-group-name').addEventListener('click', () => {
    const name = byId('edit-group-name').value.trim();
    if (!selectedId || !name) { showStatus('Saisissez un nom de groupe.', 'error'); return; }
    window.chatflow.renameGroup(String(selectedId), name);
  });
  byId('accept-call').addEventListener('click', () => {
    const callId = byId('incoming-call').dataset.callId;
    if (!callId || byId('accept-call').disabled) return;
    byId('accept-call').disabled = true;
    byId('reject-call').disabled = true;
    if (callId) window.chatflow.acceptCall(callId);
  });
  byId('reject-call').addEventListener('click', () => {
    const callId = byId('incoming-call').dataset.callId;
    if (!callId || byId('accept-call').disabled) return;
    byId('accept-call').disabled = true;
    byId('reject-call').disabled = true;
    if (callId) window.chatflow.rejectCall(callId);
  });
  byId('logout').addEventListener('click', () => {
    byId('logout').disabled = true;
    window.chatflow.logout();
  });
  window.chatflow.ready();
};

window.showGroupMembers = function (payload) {
  const host = byId('group-member-list');
  host.replaceChildren();
  let members = [];
  try { members = JSON.parse(payload || '[]'); } catch (_) {}
  if (!members.length) { host.append(element('p','text-sm text-muted','Aucun membre dans ce groupe.')); return; }
  const current = members.find(member => String(member.id) === String(accountId));
  const isAdmin = current && String(current.role || '').toUpperCase() === 'ADMIN';
  byId('edit-group-name').disabled = !isAdmin;
  byId('save-group-name').disabled = !isAdmin;
  byId('edit-group-name').placeholder = isAdmin ? 'Nom du groupe' : 'Réservé aux administrateurs';
  for (const member of members) {
    const row = element('div','flex items-center gap-3 rounded-lg border border-line p-2');
    const details = element('div','min-w-0 flex-1');
    details.append(element('p','truncate text-sm font-semibold',member.displayName || member.username || 'Membre'));
    details.append(element('p','truncate text-xs text-muted',(member.phone || '') + (member.role === 'ADMIN' ? ' · Administrateur' : '')));
    row.append(element('span','avatar h-9 w-9',initials(member.displayName || member.username || '?')),details);
    if (isAdmin && String(member.role || '').toUpperCase() !== 'ADMIN') {
      const remove = element('button','secondary group-member-remove !h-8 !px-2 !text-xs inline-flex items-center gap-1');
      remove.type='button';
      remove.append(functionalIcon('trash'), element('span','', 'Supprimer'));
      remove.setAttribute('aria-label', 'Supprimer ' + (member.displayName || member.username) + ' du groupe');
      remove.addEventListener('click', () => {
        if (remove.disabled || !confirm('Supprimer ' + (member.displayName || member.username) + ' de ce groupe ?')) return;
        remove.disabled = true;
        remove.replaceChildren(element('span','', 'Suppression…'));
        window.chatflow.removeGroupMember(String(selectedId), String(member.id));
      });
      row.append(remove);
    }
    host.append(row);
  }
};
window.showGroupContactChoices = function (payload) {
  const host = byId('add-group-contact-list'); host.replaceChildren();
  let contacts = []; try { contacts = JSON.parse(payload || '[]'); } catch (_) {}
  if (!contacts.length) { host.append(element('p','text-sm text-muted','Aucun contact disponible à ajouter.')); return; }
  for (const contact of contacts) {
    const row = element('button','group-contact-choice flex w-full items-center gap-3 rounded-lg border border-line p-2 text-left hover:bg-surface');
    row.type = 'button'; row.dataset.search = [contact.displayName,contact.username,contact.phone].join(' ').toLowerCase();
    row.append(element('span','avatar h-9 w-9',initials(contact.displayName || contact.username || '?')));
    const details = element('span','min-w-0 flex-1');
    details.append(element('span','block truncate text-sm font-semibold',contact.displayName || contact.username || 'Contact'));
    details.append(element('span','block truncate text-xs text-muted',(contact.username ? '@'+contact.username+' · ' : '')+(contact.phone || '')));
    row.append(details,element('span','text-xs font-semibold text-action','Ajouter'));
    row.addEventListener('click', () => { if (!row.disabled) { row.disabled = true; row.lastChild.textContent='Ajout…'; window.chatflow.addGroupMember(String(selectedId),String(contact.id)); } });
    host.append(row);
  }
  filterGroupContactChoices();
};
function filterGroupContactChoices() {
  const query = (byId('search-group-contact')?.value || '').trim().toLowerCase();
  const rows = [...(byId('add-group-contact-list')?.querySelectorAll('.group-contact-choice') || [])];
  let visible = 0;
  for (const row of rows) { const show = !query || row.dataset.search.includes(query); row.hidden = !show; if (show) visible++; }
  let empty = byId('no-group-contact-match');
  if (!visible && rows.length) { if (!empty) { empty = element('p','text-sm text-muted','Aucun contact ne correspond à votre recherche.'); empty.id='no-group-contact-match'; byId('add-group-contact-list').append(empty); } }
  else if (empty) empty.remove();
}
window.closeAddGroupMemberDialog = function () {
  byId('add-group-member-dialog').close();
  byId('manage-group-dialog').showModal();
  if (selectedId) window.chatflow.loadGroupMembers(String(selectedId));
};
window.updateGroupName = function (name) {
  byId('contact-name').textContent = name;
  byId('edit-group-name').value = name;
  byId('group-info-name').textContent = name;
};
window.clearSelectedConversation = function () {
  selectedId = null;
  byId('contact-name').textContent = 'Sélectionnez une conversation';
  byId('contact-detail').textContent = '';
  byId('messages').replaceChildren();
  message.value = '';
  message.disabled = true; send.disabled = true; attach.disabled = true;
  renderConversations();
};
window.incomingCall = function (callId, label, name) {
  const panel = byId('incoming-call');
  panel.dataset.callId = String(callId);
  byId('incoming-title').textContent = name || 'Appel entrant';
  byId('incoming-avatar').textContent = name ? initials(name) : '☎';
  byId('incoming-kind').textContent = 'Appel entrant · ' + label;
  byId('incoming-description').textContent = 'Vous recevez un ' + label + '.';
  byId('accept-call').disabled = false;
  byId('reject-call').disabled = false;
  panel.hidden = false;
  byId('accept-call').focus();
  showStatus('Appel entrant : ' + label + '.', 'info');
};

window.callState = function (state) {
  showStatus('Appel : ' + String(state).toLowerCase() + '.', 'info');
};

window.showVideoAttachment = function (blobId, mime, base64) {
  const player = document.querySelector('video[data-video-attachment-id="' + CSS.escape(String(blobId)) + '"]');
  if (!player) return;
  player.src = 'data:' + mime + ';base64,' + base64;
};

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

window.showAttachmentPreview = function (id, mime, base64) {
  const image = document.querySelector(
      'img[data-attachment-id="' +
      CSS.escape(String(id)) +
      '"]'
  );

  if (image) {
    image.src = 'data:' + mime + ';base64,' + base64;
  }
};

window.showPdfPreview = function (id, pages, base64) {
  document.querySelectorAll('[data-pdf-id]').forEach(button => {
    if (button.dataset.pdfId !== String(id)) return;
    const image = element('img', 'pdf-thumbnail-image');
    image.src = 'data:image/png;base64,' + base64;
    image.alt = 'Première page du document PDF';
    button.replaceChildren(image);
    button.disabled = false;
    button.hidden = false;
  });
  document.querySelectorAll('[data-pdf-summary]').forEach(summary => {
    if (summary.dataset.pdfSummary === String(id)) {
      summary.textContent = pages + (Number(pages) === 1 ? ' page · ' : ' pages · ')
        + summary.dataset.size + ' · PDF';
    }
  });
};

window.pdfPreviewFailed = function (id, message) {
  document.querySelectorAll('[data-pdf-id]').forEach(button => {
    if (button.dataset.pdfId !== String(id)) return;
    button.hidden = true;
    button.parentNode.title = message || 'Aperçu indisponible. Le téléchargement reste disponible.';
  });
};

function historyFailed(id) {
  if (id === selectedId) {
    byId('messages').replaceChildren(
        element(
            'p',
            'text-center text-sm text-muted',
            'Impossible de charger les messages.'
        )
    );
  }
}

function refreshSearch() {
  if (
      !byId('people').hidden &&
      search.value.trim().length >= 2
  ) {
    window.chatflow.search(search.value.trim(), true);
  }
}

function liveConnectionFailed(message) {
  const banner = byId('live-status');
  banner.hidden = true;
  banner.dataset.state = 'reconnecting';
  showStatus('Connexion temps réel interrompue. Nouvelle tentative automatique en cours.', 'error');
}

function liveConnectionRestored() {
  // A successful socket reconnection is a normal background event, not a user notification.
  const banner = byId('live-status');
  banner.hidden = true;
  banner.textContent = '';
  banner.dataset.state = 'connected';
}

// --------------------------------------------------
// RESULTAT DE L'ENVOI D'UNE PIECE JOINTE
// --------------------------------------------------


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

function attachmentFinished(message, successful = false) {
  attachmentBusy = false;
  voiceRecording = false;
  setFunctionalIcon(voiceRecord, 'microphone');
  voiceRecord.title = 'Enregistrer un message vocal';

  attach.disabled = !selectedId;
  voiceRecord.disabled = !selectedId;
  videoRecord.disabled = !selectedId;

  if (successful) {
    // Envoi réussi
    // Voice and video recordings are not staged, so only drop the file that was sent.
    for (const [conversationId, item] of staged) {
      if (item === failedAttachment) staged.delete(conversationId);
    }
    failedAttachment = null;
    attachment.value = '';
    videoAttachment.value = '';

    showStatus(message, 'success');

  } else {
    // Envoi échoué : garder le fichier pour réessayer
    showStatus(message, 'error', true);
  }
  renderStagedFile();
}

// --------------------------------------------------
// RESULTAT DU TELECHARGEMENT
// --------------------------------------------------

function attachmentDownloadFinished(blobId, message, type = 'info') {
  downloading.delete(blobId);
  document.querySelectorAll('button[data-download-id]').forEach(button => {
    if (button.dataset.downloadId === blobId) button.disabled = false;
  });
  showStatus(message, type);
}

window.closeIncomingCall = function () {
  const panel = byId('incoming-call');
  const wasOpen = !panel.hidden;
  panel.hidden = true;
  delete panel.dataset.callId;
  if (wasOpen) byId('message').focus();
};
window.incomingCallFailed = function () {
  byId('accept-call').disabled = false;
  byId('reject-call').disabled = false;
};

// Keep keyboard navigation inside the incoming call dialog while it is visible.
document.addEventListener('keydown', event => {
  if (byId('incoming-call').hidden) return;
  if (event.key === 'Escape') {
    event.preventDefault();
    if (!byId('reject-call').disabled) byId('reject-call').click();
  } else if (event.key === 'Tab') {
    event.preventDefault();
    const target = document.activeElement === byId('accept-call')
        ? byId('reject-call') : byId('accept-call');
    if (!target.disabled) target.focus();
  }
});
