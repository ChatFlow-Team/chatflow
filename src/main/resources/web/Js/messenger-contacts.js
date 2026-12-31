'use strict';

// Barre latérale et en-tête : conversations, contacts, recherche.

let knownFriends = [];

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

function refreshSearch() {
  if (
      !byId('people').hidden &&
      search.value.trim().length >= 2
  ) {
    window.chatflow.search(search.value.trim(), true);
  }
}
