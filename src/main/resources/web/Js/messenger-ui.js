'use strict';

// Outils d’interface communs : DOM, icônes, notifications, formats, son.

let imageLightbox;
let imageLightboxImage;

// Conserver un seul contexte audio
let audioContext = null;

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
