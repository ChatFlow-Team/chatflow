package com.chaflow.client.view;

import java.io.IOException;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

final class MessengerGroupsCoordinator {
    private final MessengerView view;

    MessengerGroupsCoordinator(MessengerView view) {
        this.view = view;
    }

    void createGroup(String name, String memberIdList) {
        view.run(() -> {
            try {
                List<Long> ids = resolveContactIds(memberIdList);
                if (ids.isEmpty())
                    throw new IllegalArgumentException("Sélectionnez au moins un contact existant.");
                Map<String, Object> created = view.chat().createGroup(view.account().token(), name, ids);
                long id = MessengerView.number(created, "conversationId");
                String groupName = MessengerView.text(created, "displayName");
                view.onUi(() -> {
                    view.refreshConversations();
                    view.select(id, groupName, "", "GROUPE");
                    view.status("Groupe « " + groupName + " » créé.");
                });
            } catch (Exception error) {
                view.onUi(() -> view.status("Création du groupe impossible : "
                        + MessengerView.errorMessage(error)));
            }
        });
    }

    void addGroupMember(String conversationId, String userId) {
        view.run(() -> {
            try {
                long id = Long.parseLong(conversationId);
                long target = Long.parseLong(userId);
                Map<String, Object> member = view.chat().addGroupMember(view.account().token(), id, target);
                String updatedMembers = MessengerView.JSON.writeValueAsString(
                        view.chat().groupMembers(view.account().token(), id));
                view.onUi(() -> {
                    view.refreshConversations();
                    view.page().call("showGroupMembers", updatedMembers);
                    view.page().call("closeAddGroupMemberDialog");
                    view.status(MessengerView.text(member, "displayName") + " a été ajouté au groupe.");
                });
            } catch (Exception error) {
                view.onUi(() -> view.status("Ajout du membre impossible : "
                        + MessengerView.errorMessage(error)));
            }
        });
    }

    void loadGroupMembers(String conversationId) {
        view.run(() -> {
            try {
                long id = Long.parseLong(conversationId);
                List<Map<String, Object>> members = view.chat().groupMembers(view.account().token(), id);
                String payload = MessengerView.JSON.writeValueAsString(members);
                view.onUi(() -> view.page().call("showGroupMembers", payload));
            } catch (Exception error) {
                view.onUi(() -> view.status("Impossible de charger les membres : "
                        + MessengerView.errorMessage(error)));
            }
        });
    }

    void loadGroupContacts(String conversationId) {
        view.run(() -> {
            try {
                List<Map<String, Object>> contacts = view.chat().friends(view.account().token());
                List<Map<String, Object>> members =
                        view.chat().groupMembers(view.account().token(), Long.parseLong(conversationId));
                Set<String> existing = new HashSet<>();
                for (Map<String, Object> member : members) {
                    existing.add(String.valueOf(member.get("id")));
                }
                contacts.removeIf(contact -> existing.contains(String.valueOf(contact.get("id"))));
                String payload = MessengerView.JSON.writeValueAsString(contacts);
                view.onUi(() -> view.page().call("showGroupContactChoices", payload));
            } catch (Exception error) {
                view.onUi(() -> view.status("Impossible de charger les contacts : "
                        + MessengerView.errorMessage(error)));
            }
        });
    }

    void renameGroup(String conversationId, String name) {
        view.run(() -> {
            try {
                long id = Long.parseLong(conversationId);
                Map<String, Object> updated = view.chat().renameGroup(view.account().token(), id, name);
                if (!Boolean.TRUE.equals(updated.get("updated"))) {
                    throw new IllegalStateException("Le serveur n’a pas confirmé le changement du nom.");
                }
                view.onUi(() -> {
                    view.refreshConversations();
                    view.status("Nom du groupe modifié.");
                    view.page().call("updateGroupName", MessengerView.text(updated, "displayName"));
                });
            } catch (Exception error) {
                view.onUi(() -> view.status("Modification du nom impossible : "
                        + MessengerView.errorMessage(error)));
            }
        });
    }

    void removeGroupMember(String conversationId, String userId) {
        view.run(() -> {
            try {
                long id = Long.parseLong(conversationId);
                long target = Long.parseLong(userId);
                Map<String, Object> result = view.chat().removeGroupMember(view.account().token(), id, target);
                if (!Boolean.TRUE.equals(result.get("removed"))) {
                    throw new IllegalStateException("Le serveur n’a pas confirmé la suppression du membre.");
                }
                String updatedMembers = null;
                if (target != view.account().userId()) {
                    updatedMembers = MessengerView.JSON.writeValueAsString(
                            view.chat().groupMembers(view.account().token(), id));
                }
                String membersPayload = updatedMembers;
                view.onUi(() -> {
                    view.refreshConversations();
                    if (target == view.account().userId()) {
                        view.status("Vous avez quitté le groupe.");
                        view.clearSelectedConversation(id);
                    } else {
                        view.page().call("showGroupMembers", membersPayload);
                        view.status("Membre supprimé du groupe.");
                    }
                });
            } catch (Exception error) {
                view.onUi(() -> {
                    if (view.selectedConversationId() > 0
                            && String.valueOf(view.selectedConversationId()).equals(conversationId)) {
                        loadGroupMembers(conversationId);
                    }
                    view.status("Suppression impossible : " + MessengerView.errorMessage(error));
                });
            }
        });
    }

    private List<Long> resolveContactIds(String memberIdList) throws IOException {
        if (memberIdList == null || memberIdList.isBlank()) return List.of();
        Set<Long> allowed = new HashSet<>();
        for (Map<String, Object> friend : view.messenger().friends(view.account().token())) {
            allowed.add(MessengerView.number(friend, "id"));
        }
        LinkedHashSet<Long> selected = new LinkedHashSet<>();
        for (String raw : memberIdList.split("[,;\\n]+")) {
            String value = raw.trim();
            if (value.isEmpty()) continue;
            long id;
            try {
                id = Long.parseLong(value);
            } catch (NumberFormatException error) {
                throw new IllegalArgumentException("Contact sélectionné invalide.");
            }
            if (!allowed.contains(id)) {
                throw new IllegalArgumentException("Un contact sélectionné ne figure plus dans votre liste de contacts.");
            }
            if (id == view.account().userId()) {
                throw new IllegalArgumentException("Vous ne pouvez pas vous ajouter vous-même.");
            }
            selected.add(id);
        }
        if (selected.size() > 9) {
            throw new IllegalArgumentException("Un groupe peut contenir au maximum 10 personnes, vous compris.");
        }
        return List.copyOf(selected);
    }

    @SuppressWarnings("unused")
    private List<Long> resolvePhoneNumbers(String phoneList) throws IOException {
        if (phoneList == null || phoneList.isBlank()) return List.of();
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        for (String raw : phoneList.split("[,;\\n]+")) {
            String phone = raw.trim();
            if (phone.isEmpty()) continue;
            String normalized = phone.replaceAll("[\\s().-]", "");
            if (!normalized.matches("\\+?[0-9]{8,15}")) {
                throw new IllegalArgumentException("Numéro invalide : " + phone);
            }
            List<Map<String, Object>> results = view.messenger().search(view.account().token(), normalized);
            Map<String, Object> match = results.stream()
                    .filter(row -> normalized.equals(Objects.toString(row.get("phone"), "")
                            .replaceAll("[\\s().-]", "")))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Aucun compte ChatFlow trouvé pour " + phone));
            ids.add(MessengerView.number(match, "id"));
        }
        if (ids.size() > 9) {
            throw new IllegalArgumentException("Un groupe peut contenir au maximum 10 personnes, vous compris.");
        }
        return List.copyOf(ids);
    }
}
