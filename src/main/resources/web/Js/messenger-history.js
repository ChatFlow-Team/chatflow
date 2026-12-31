'use strict';

// Historique : affichage des messages et des appels passés.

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
