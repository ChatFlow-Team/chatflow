'use strict';

const byId = id => document.getElementById(id);
const search = byId('search');
const message = byId('message');
const send = byId('send');
const attachment = byId('attachment');
const attach = byId('attach');
const drafts = new Map();
const pending = new Set();
const downloading = new Set();
let attachmentBusy = false;
let accountId;
let selectedId;
let conversations = [];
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
    .map(word => Array.from(word)[0] || '').join('').toLocaleUpperCase('fr') || '?';
}

function conversationName(conversation) {
  return conversation.displayName || 'Conversation n° ' + conversation.id;
}

function showIdentity(id, name, username) {
  accountId = id;
  byId('account-avatar').textContent = initials(name);
  byId('account-name').textContent = name;
  byId('account-detail').textContent = 'Connecté · @' + username;
}

function showStatus(message) {
  byId('status').textContent = message;
  byId('status').hidden = !message;
}

function dateKey(date) {
  return date.toLocaleDateString('fr-FR');
}

function dayLabel(date) {
  const today = new Date();
  if (dateKey(date) === dateKey(today)) return 'Aujourd’hui';
  today.setDate(today.getDate() - 1);
  if (dateKey(date) === dateKey(today)) return 'Hier';
  return date.toLocaleDateString('fr-FR', { day: 'numeric', month: 'short', year: 'numeric' });
}

function timeLabel(date) {
  return date.toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' });
}

function renderConversations() {
  const list = byId('conversations');
  const focusedId = document.activeElement.dataset.conversation;
  list.textContent = '';
  if (!conversations.length) {
    list.append(element('li', 'text-sm text-muted', 'Aucune conversation pour le moment.'));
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
    if (active) button.setAttribute('aria-current', 'true');
    button.addEventListener('click', () => window.chatflow.select(conversation.id));

    const description = element('span', 'min-w-0 flex-1');
    description.append(
      element('span', 'block truncate text-[13px] font-semibold', name),
      element('span', 'block truncate text-[11px] text-muted', conversation.lastMessage || 'Démarrer la discussion')
    );
    const metadata = element('span', 'flex shrink-0 flex-col items-end gap-0.5 text-[10px] text-muted');
    if (conversation.lastActivity) {
      metadata.append(element('span', '', dateKey(date) === dateKey(new Date()) ? timeLabel(date) : dayLabel(date)));
    }
    if (!active && Number(conversation.unreadCount) > 0) {
      const badge = element('span', 'rounded-full bg-action px-1.5 text-white', conversation.unreadCount);
      badge.setAttribute('aria-label', conversation.unreadCount + ' messages non lus');
      metadata.append(badge);
    }
    button.append(element('span', 'avatar conversation-avatar h-[34px] w-[34px]', initials(name)), description, metadata);
    row.append(button);
    list.append(row);
    if (focusedId === conversation.id) button.focus();
  }
}

function updateConversations(payload) {
  conversations = JSON.parse(payload);
  const current = conversations.find(conversation => conversation.id === selectedId);
  if (current) showContact(conversationName(current), current.username, current.status);
  renderConversations();
}

function showContact(name, username, status) {
  const avatar = byId('contact-avatar');
  const detail = byId('contact-detail');
  avatar.hidden = false;
  avatar.textContent = initials(name);
  byId('contact-name').textContent = name;
  detail.classList.toggle('text-success', status === 'EN_LIGNE');
  detail.textContent = status === 'EN_LIGNE' ? '●  En ligne' :
    status === 'HORS_LIGNE' ? 'Hors ligne' : username ? '@' + username : '';
}

function selectConversation(id, name, username, status) {
  if (selectedId !== id) {
    if (selectedId) drafts.set(selectedId, message.value);
    selectedId = id;
    message.value = drafts.get(id) || '';
    message.disabled = false;
    attach.disabled = attachmentBusy;
    send.disabled = pending.has(id);
    byId('messages').replaceChildren(element('p', 'text-center text-sm text-muted', 'Chargement…'));
  }
  showContact(name, username, status);
  renderConversations();
}

function showMessages(id, payload) {
  if (id !== selectedId) return;
  const rows = JSON.parse(payload).sort((a, b) => {
    return new Date(a.sentAt).getTime() -
        new Date(b.sentAt).getTime();
  });
  const history = byId('history');
  const list = byId('messages');
  const previousHeight = history.scrollHeight;
  const atBottom = previousHeight - history.scrollTop - history.clientHeight < 40;
  const previousTop = history.scrollTop;
  list.textContent = '';
  if (!rows.length) {
    list.append(element('p', 'text-center text-sm text-muted', 'Aucun message pour le moment.'));
    return;
  }

  let previousDay;
  for (const entry of rows) {
    const mine = entry.senderId === accountId;
    const date = new Date(entry.sentAt);
    const day = dateKey(date);
    if (day !== previousDay) {
      list.append(element('p', 'text-center text-[11px] font-semibold text-muted', dayLabel(date)));
      previousDay = day;
    }

    const line = element('div', mine ? 'message-line justify-end' : 'message-line');
    if (!mine) {
      const avatar = element('span', 'avatar h-[25px] w-[25px] text-xs', initials(entry.displayName || entry.username));
      avatar.title = entry.displayName || entry.username;
      line.append(avatar);
    }
    const bubble = element('div', mine ? 'message-bubble message-sent' : 'message-bubble');
    let sideAction = null;
    if (entry.attachment) {
      const file = entry.attachment;
      const isImage = String(file.contentType || '').startsWith('image/')
        && Number(file.byteSize || 0) <= 4 * 1024 * 1024;

      const download = element('button', isImage ? 'attachment-download-overlay' : 'attachment-download');
      download.type = 'button';
      download.setAttribute('aria-label', 'Télécharger ' + file.filename);
      download.title = 'Télécharger ' + file.filename;
      download.append(downloadIcon());
      download.addEventListener('click', () => window.chatflow.downloadAttachment(String(file.id), file.filename));

      if (isImage) {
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
        const name = element('span', 'block max-w-[240px] truncate text-sm font-semibold', file.filename);
        name.title = file.filename;
        bubble.append(name);
        sideAction = download;
      }
    } else {
      bubble.append(element('p', 'whitespace-pre-wrap', entry.content || ''));
    }
    bubble.append(element('p', mine ? 'text-[10px] text-white' : 'text-[10px] text-muted', timeLabel(date)));
    line.append(bubble);
    if (sideAction) line.append(sideAction);
    list.append(line);
  }
  history.scrollTop = atBottom ? history.scrollHeight : previousTop;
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
  if (!people.length) list.append(element('li', 'py-2 text-xs text-muted', empty));
  for (const person of people) {
    const row = element('li', 'border-b border-line py-2');
    const description = element('p', 'break-words text-[13px] font-semibold', person.displayName);
    const username = element('p', 'break-words text-[11px] text-muted', '@' + person.username);
    const actions = element('div', 'mt-1 flex flex-wrap gap-2');
    actions.append(...buttons(person));
    row.append(description, username, actions);
    list.append(row);
  }
}

function messageContact(person) {
  return action('Message', () => window.chatflow.openDirect(person.id, person.displayName, person.username, person.status || ''));
}

function showSearch(payload) {
  byId('conversations').hidden = true;
  byId('conversations').classList.remove('flex');
  byId('people').hidden = false;
  renderPeople('search-results', JSON.parse(payload), 'Aucun compte trouvé.', person => [
    messageContact(person),
    action('Ajouter', () => window.chatflow.changeContact('add', person.id), person.isFriend || Boolean(person.pendingStatus)),
  ]);
}

function showContacts(friends, requests) {
  renderPeople('friends', JSON.parse(friends), 'Aucun contact.', person => [
    messageContact(person),
    action('Retirer', () => window.chatflow.changeContact('remove', person.id)),
  ]);
  renderPeople('requests', JSON.parse(requests), 'Aucune demande en attente.', person => [
    action('Accepter', () => window.chatflow.changeContact('accept', person.requestId)),
    action('Refuser', () => window.chatflow.changeContact('decline', person.requestId)),
  ]);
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
  byId('search-form').addEventListener('submit', event => {
    event.preventDefault();
    window.chatflow.search(search.value.trim(), false);
  });
  byId('clear-search').addEventListener('click', () => {
    window.chatflow.cancelSearch();
    clearSearch();
    search.focus();
  });
  byId('composer').addEventListener('submit', event => {
    event.preventDefault();

    const body = message.value.trim();

    if (!selectedId || !body || pending.has(selectedId)) return;

    pending.add(selectedId);
    send.disabled = true;

    // Jouer le petit son d'envoi
    playSendSound();

    // Envoyer le message au serveur
    window.chatflow.send(body);
  });
  attach.addEventListener('click', () => attachment.click());
  attachment.addEventListener('change', () => {
    const file = attachment.files && attachment.files[0];
    if (!file || attachmentBusy || !selectedId) return;
    const conversation = selectedId;
    if (file.size === 0 || file.size > 12 * 1024 * 1024) {
      showStatus('Choisissez un fichier de 1 octet à 12 Mo.');
      attachment.value = '';
      return;
    }
    attachmentBusy = true;
    attach.disabled = true;
    const reader = new FileReader();
    reader.onload = () => {
      const encoded = String(reader.result).split(',', 2)[1] || '';
      window.chatflow.upload(conversation, file.name, file.type || 'application/octet-stream', encoded);
    };
    reader.onerror = () => attachmentFinished('Impossible de lire ce fichier. Vérifiez son existence et vos droits d’accès.');
    reader.onabort = () => attachmentFinished('Lecture du fichier annulée.');
    try {
      reader.readAsDataURL(file);
    } catch (error) {
      attachmentFinished('Impossible de lire ce fichier. Vérifiez son existence et vos droits d’accès.');
    }
  });
  byId('logout').addEventListener('click', () => {
    byId('logout').disabled = true;
    window.chatflow.logout();
  });
  window.chatflow.ready();
};

window.showAttachmentPreview = function (id, mime, base64) {
  const image = document.querySelector('img[data-attachment-id="' + String(id).replace(/[^0-9]/g, '') + '"]');
  if (image) image.src = 'data:' + mime + ';base64,' + base64;
};

function historyFailed(id) {
  if (id === selectedId) {
    byId('messages').replaceChildren(element('p', 'text-center text-sm text-muted', 'Impossible de charger les messages.'));
  }
}

function refreshSearch() {
  if (!byId('people').hidden && search.value.trim().length >= 2) {
    window.chatflow.search(search.value.trim(), true);
  }
}

function liveConnectionFailed(message) {
  const banner = byId('live-status');
  banner.textContent = 'Réception en temps réel interrompue. Déconnectez-vous puis reconnectez-vous. ' + message;
  banner.hidden = false;
}

function attachmentFinished(message) {
  attachmentBusy = false;
  attach.disabled = !selectedId;
  attachment.value = '';
  showStatus(message);
}

function attachmentDownloadFinished(blobId, message) {
  downloading.delete(blobId);
  document.querySelectorAll('button[data-download-id]').forEach(button => {
    if (button.dataset.downloadId === blobId) button.disabled = false;
  });
  showStatus(message);
}


const NotificationManager = (() => {
  const container = document.getElementById("notification-container");
  const timers = new Map();

  const styles = {
    success: {
      title: "Opération réussie",
      icon: "✓",
      border: "border-l-green-500",
      iconBg: "bg-green-100",
      iconColor: "text-green-700",
      progress: "bg-green-500"
    },
    error: {
      title: "Opération échouée",
      icon: "✕",
      border: "border-l-red-500",
      iconBg: "bg-red-100",
      iconColor: "text-red-700",
      progress: "bg-red-500"
    },
    info: {
      title: "Information",
      icon: "i",
      border: "border-l-blue-500",
      iconBg: "bg-blue-100",
      iconColor: "text-blue-700",
      progress: "bg-blue-500"
    }
  };

  function show(message, type = "success") {
    if (!container) return;

    const style = styles[type] || styles.info;
    const id = crypto.randomUUID();

    const notification = document.createElement("div");

    notification.className = [
      "pointer-events-auto relative flex w-full items-start gap-3",
      "overflow-hidden rounded-xl border border-l-4 border-gray-200",
      "bg-white p-4 shadow-xl",
      style.border,
      "opacity-0 translate-x-6",
      "transition-all duration-300 ease-out"
    ].join(" ");

    const icon = document.createElement("span");
    icon.className = [
      "flex h-9 w-9 shrink-0 items-center justify-center",
      "rounded-lg text-lg font-bold",
      style.iconBg,
      style.iconColor
    ].join(" ");
    icon.textContent = style.icon;

    const content = document.createElement("div");
    content.className = "min-w-0 flex-1";

    const title = document.createElement("p");
    title.className = "mb-1 text-sm font-bold text-gray-900";
    title.textContent = style.title;

    const description = document.createElement("p");
    description.className =
        "break-words text-xs leading-relaxed text-gray-600";
    description.textContent = message;

    content.append(title, description);

    const close = document.createElement("button");
    close.type = "button";
    close.className = [
      "flex h-7 w-7 shrink-0 items-center justify-center",
      "rounded-md text-lg text-gray-400",
      "transition hover:bg-gray-100 hover:text-gray-800"
    ].join(" ");
    close.setAttribute("aria-label", "Fermer la notification");
    close.textContent = "×";

    const progress = document.createElement("div");
    progress.className = [
      "absolute bottom-0 left-0 h-[3px] w-full",
      style.progress,
      "transition-[width] duration-[20000ms] linear"
    ].join(" ");

    notification.append(icon, content, close, progress);
    container.appendChild(notification);

    let leaving = false;

    function dismiss() {
      if (leaving) return;
      leaving = true;

      clearTimeout(timers.get(id));
      timers.delete(id);

      notification.classList.remove(
          "translate-x-0",
          "opacity-100"
      );

      notification.classList.add(
          "translate-x-6",
          "opacity-0"
      );

      setTimeout(() => notification.remove(), 300);
    }

    close.addEventListener("click", dismiss);

    requestAnimationFrame(() => {
      notification.classList.remove("translate-x-6", "opacity-0");
      notification.classList.add("translate-x-0", "opacity-100");

      requestAnimationFrame(() => {
        progress.classList.remove("w-full");
        progress.classList.add("w-0");
      });
    });

    timers.set(id, setTimeout(dismiss, 20000));
  }

  return {
    success: message => show(message, "success"),
    error: message => show(message, "error"),
    info: message => show(message, "info")
  };
})();