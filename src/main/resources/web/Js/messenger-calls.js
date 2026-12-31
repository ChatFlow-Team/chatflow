'use strict';

// Appels : notifications et fenêtre d’appel entrant.

window.groupCallNotification = function(kind, groupName, callId) {
  const isVideo = String(kind || '').toUpperCase() === 'VIDEO';
  const panel = byId('incoming-call');
  panel.dataset.callId = String(callId);
  panel.dataset.callType = 'group';
  byId('incoming-title').textContent = groupName || 'Appel de groupe';
  byId('incoming-avatar').textContent = groupName ? initials(groupName) : '☎';
  byId('incoming-kind').textContent = 'Appel de groupe entrant · ' + (isVideo ? 'vidéo' : 'audio');
  byId('incoming-description').textContent = isVideo
      ? 'Une conversation de groupe vous invite à rejoindre un appel vidéo. Votre caméra et votre microphone seront utilisés.'
      : 'Une conversation de groupe vous invite à rejoindre un appel audio. Votre microphone sera utilisé.';
  byId('accept-call').disabled = false;
  byId('reject-call').disabled = false;
  panel.hidden = false;
  byId('accept-call').focus();
  showStatus((isVideo ? 'Appel vidéo' : 'Appel audio') + ' de groupe' +
      (groupName ? ' · ' + groupName : '') + ' : invitation reçue.', 'info');
};

window.incomingCall = function (callId, label, name) {
  const panel = byId('incoming-call');
  panel.dataset.callId = String(callId);
  panel.dataset.callType = 'private';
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

window.closeIncomingCall = function () {
  const panel = byId('incoming-call');
  const wasOpen = !panel.hidden;
  panel.hidden = true;
  delete panel.dataset.callId;
  delete panel.dataset.callType;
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
