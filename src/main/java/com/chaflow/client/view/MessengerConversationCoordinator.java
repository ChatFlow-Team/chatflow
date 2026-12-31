package com.chaflow.client.view;

import com.chaflow.client.SocketClient;

import java.io.IOException;
import java.util.List;
import java.util.Map;

final class MessengerConversationCoordinator {
    private final MessengerView view;

    MessengerConversationCoordinator(MessengerView view) {
        this.view = view;
    }

    void refreshConversations() {
        view.incrementPendingConversationRefreshes();
        view.run(() -> {
            try {
                List<Map<String, Object>> rows =
                        view.messenger().conversations(view.account().token());
                String json = MessengerView.JSON.writeValueAsString(rows);
                view.onUi(() -> {
                    if (!view.conversations.equals(rows)) {
                        view.conversations = rows;
                        view.page().call("updateConversations", json);
                    }
                    if (view.selectedId > 0
                            && rows.stream().noneMatch(row -> MessengerView.number(row, "id") == view.selectedId)) {
                        view.selectedId = -1;
                        view.page().call("clearSelectedConversation");
                    }
                    if (view.selectedId < 0 && !rows.isEmpty()) select(rows.getFirst());
                });
            } finally {
                view.onUi(view::decrementPendingConversationRefreshes);
            }
        });
    }

    void select(Map<String, Object> conversation) {
        long id = MessengerView.number(conversation, "id");
        select(id, MessengerView.text(conversation, "displayName"),
                MessengerView.text(conversation, "username"),
                MessengerView.text(conversation, "status"));
    }

    void select(long id, String name, String username, String presence) {
        view.selectedId = id;
        view.attachments().cancelThumbnails();
        view.selectionVersion++;
        view.status("");
        view.page().call("selectConversation", Long.toString(id),
                name.isBlank() ? "Conversation n° " + id : name, username, presence);
        loadHistory();
    }

    void loadHistory() {
        long id = view.selectedId;
        long version = view.selectionVersion;
        view.run(() -> {
            try {
                String payload = MessengerView.JSON.writeValueAsString(
                        view.chat().messages(view.account().token(), id));
                view.onUi(() -> {
                    if (view.selectionVersion == version) {
                        view.page().call("showMessages", Long.toString(id), payload);
                    }
                    refreshConversations();
                });
            } catch (IOException error) {
                if (error instanceof SocketClient.ServerException) view.attachments().invalidateAll();
                view.onUi(() -> {
                    if (view.selectionVersion == version) {
                        view.page().call("historyFailed", Long.toString(id));
                        view.status(MessengerView.errorMessage(error));
                    }
                });
            }
        });
    }

    void refreshHistory() {
        if (view.selectedId > 0) loadHistory();
    }

    void select(String id) {
        view.conversations.stream()
                .filter(row -> Long.toString(MessengerView.number(row, "id")).equals(id))
                .findFirst()
                .ifPresent(this::select);
    }

    void openDirect(String userId, String name, String username, String presence) {
        long version = ++view.selectionVersion;
        view.run(() -> {
            long id = view.chat().openDirect(view.account().token(), Long.parseLong(userId));
            view.onUi(() -> {
                if (view.selectionVersion == version) {
                    view.contacts().invalidateSearch();
                    view.page().call("clearSearch");
                    select(id, name, username, presence);
                } else {
                    refreshConversations();
                }
            });
        });
    }

    void send(String body) {
        long id = view.selectedId;
        if (id < 0) return;
        view.run(() -> {
            try {
                view.chat().sendMessage(view.account().token(), id, body);
                view.onUi(() -> {
                    view.page().call("messageFinished", Long.toString(id), body, true);
                    view.status("");
                    if (view.selectedId == id) loadHistory();
                    else refreshConversations();
                });
            } catch (IOException error) {
                view.onUi(() -> {
                    view.page().call("messageFinished", Long.toString(id), body, false);
                    view.status(MessengerView.errorMessage(error));
                });
            }
        });
    }
}
