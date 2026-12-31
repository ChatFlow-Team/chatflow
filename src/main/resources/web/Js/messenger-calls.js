'use strict';

// Appels : notifications et fenêtre d’appel entrant.

window.groupCallNotification = function(kind, groupName) {
  const isVideo = String(kind || '').toUpperCase() === 'VIDEO';
  showStatus((isVideo ? 'Appel vidéo' : 'Appel audio') + ' de groupe' +
      (groupName ? ' · ' + groupName : '') + ' : invitation reçue.', 'info');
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
