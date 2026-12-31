'use strict';

// Pièces jointes : sélection, envoi, téléchargement et aperçus.

// File picked for each conversation, waiting for the user to click Send.
const staged = new Map();
let pdfDraftRevision = 0;
const downloading = new Set();
let attachmentBusy = false;
let failedAttachment = null;

// Configuration des pièces jointes
const MAX_ATTACHMENT_SIZE = 12 * 1024 * 1024;
const ALLOWED_EXTENSIONS = [
  'png', 'jpg', 'jpeg', 'gif', 'webp',
  'pdf', 'doc', 'docx', 'txt', 'webm', 'ogg', 'wav', 'm4a', 'mp4', 'mov'
];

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

window.showVideoAttachment = function (blobId, mime, base64) {
  const player = document.querySelector('video[data-video-attachment-id="' + CSS.escape(String(blobId)) + '"]');
  if (!player) return;
  player.src = 'data:' + mime + ';base64,' + base64;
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

function attachmentDownloadFinished(blobId, message, type = 'info') {
  downloading.delete(blobId);
  document.querySelectorAll('button[data-download-id]').forEach(button => {
    if (button.dataset.downloadId === blobId) button.disabled = false;
  });
  showStatus(message, type);
}
