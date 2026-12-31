'use strict';

// Démarrage : références DOM, état partagé, branchement des événements, conversation active.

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
let accountId;
let selectedId;
let conversations = [];

function showIdentity(id, name, username) {
  accountId = id;

  byId('account-avatar').textContent = initials(name);
  byId('account-name').textContent = name;
  byId('account-detail').textContent = 'Connecté · @' + username;
}

// Small windows show either the list or the chat.
document.getElementById('chat-back').addEventListener('click', () => {
  document.querySelector('.messenger-window').classList.remove('chat-open');
});

function selectConversation(id, name, username, status) {
  document.querySelector('.messenger-window').classList.add('chat-open');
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

window.clearSelectedConversation = function () {
  selectedId = null;
  document.querySelector('.messenger-window').classList.remove('chat-open');
  byId('contact-name').textContent = 'Sélectionnez une conversation';
  byId('contact-detail').textContent = '';
  byId('messages').replaceChildren();
  message.value = '';
  message.disabled = true; send.disabled = true; attach.disabled = true;
  renderConversations();
};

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
