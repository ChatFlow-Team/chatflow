package com.chaflow.client.view;

import java.io.IOException;

final class MessengerContactsCoordinator {
    private final MessengerView view;
    private long searchVersion;

    MessengerContactsCoordinator(MessengerView view) {
        this.view = view;
    }

    void refresh() {
        view.run(() -> {
            String friends = MessengerView.JSON.writeValueAsString(
                    view.messenger().friends(view.account().token()));
            String requests = MessengerView.JSON.writeValueAsString(
                    view.messenger().friendRequests(view.account().token()));
            view.onUi(() -> view.page().call("showContacts", friends, requests));
        });
    }

    void search(String query, boolean keepStatus) {
        long version = ++searchVersion;
        if (query.length() < 2) {
            view.status("Saisissez au moins deux caractères.");
            return;
        }
        if (!keepStatus) view.status("");

        view.run(() -> {
            try {
                String payload = MessengerView.JSON.writeValueAsString(
                        view.messenger().search(view.account().token(), query));
                view.onUi(() -> {
                    if (searchVersion == version) view.page().call("showSearch", payload);
                });
            } catch (IOException error) {
                view.onUi(() -> {
                    if (searchVersion == version) view.status(MessengerView.errorMessage(error));
                });
            }
        });
    }

    void invalidateSearch() {
        searchVersion++;
    }

    void cancelSearch() {
        invalidateSearch();
        view.status("");
    }

    void changeContact(String action, String personId) {
        view.run(() -> {
            long id = Long.parseLong(personId);
            String feedback = switch (action) {
                case "add" -> MessengerView.text(
                        view.messenger().friendRequest(view.account().token(), id), "message");
                case "remove" -> {
                    view.messenger().removeFriend(view.account().token(), id);
                    yield "Contact retiré.";
                }
                case "accept", "decline" -> {
                    view.messenger().respond(
                            view.account().token(), id, "accept".equals(action));
                    yield "Demande traitée.";
                }
                default -> throw new IllegalArgumentException("Action inconnue.");
            };
            view.onUi(() -> {
                view.status(feedback);
                view.page().call("refreshSearch");
                view.refresh();
            });
        });
    }
}
