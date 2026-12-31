'use strict';

// Groupes : membres, ajout de contacts, nom du groupe.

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
