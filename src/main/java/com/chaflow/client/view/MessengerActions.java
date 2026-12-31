package com.chaflow.client.view;

/** JavaScript-facing bridge for the messenger page. */
public final class MessengerActions {
    private final MessengerView view;

    public MessengerActions(MessengerView view) {
        this.view = view;
    }

    public void ready() {
        view.initialize();
    }

    public void select(String id) {
        view.conversationCoordinator().select(id);
    }

    public void search(String query, boolean keepStatus) {
        view.contacts().search(query, keepStatus);
    }

    public void cancelSearch() {
        view.contacts().cancelSearch();
    }

    public void openDirect(String userId, String name, String username, String presence) {
        view.conversationCoordinator().openDirect(userId, name, username, presence);
    }

    public void changeContact(String action, String personId) {
        view.contacts().changeContact(action, personId);
    }

    public void createGroup(String name, String memberIdList) {
        view.groups().createGroup(name, memberIdList);
    }

    public void addGroupMember(String conversationId, String userId) {
        view.groups().addGroupMember(conversationId, userId);
    }

    public void loadGroupMembers(String conversationId) {
        view.groups().loadGroupMembers(conversationId);
    }

    public void loadGroupContacts(String conversationId) {
        view.groups().loadGroupContacts(conversationId);
    }

    public void renameGroup(String conversationId, String name) {
        view.groups().renameGroup(conversationId, name);
    }

    public void removeGroupMember(String conversationId, String userId) {
        view.groups().removeGroupMember(conversationId, userId);
    }

    public void send(String body) {
        view.conversationCoordinator().send(body);
    }

    public void startVoiceRecording(String conversationId) {
        view.attachments().startVoiceRecording(conversationId);
    }

    public void stopVoiceRecording() {
        view.attachments().stopVoiceRecording();
    }

    public void cancelVoiceRecording() {
        view.attachments().cancelVoiceRecording();
    }

    public void sendVoiceRecording() {
        view.attachments().sendVoiceRecording();
    }

    public void upload(String conversationId, String filename, String contentType, String base64Data) {
        view.attachments().upload(conversationId, filename, contentType, base64Data);
    }

    public void previewAttachment(String blobId) {
        view.attachments().previewAttachment(blobId);
    }

    public void releaseAudioPreview(String uri) {
        view.attachments().releaseAudioPreview(uri);
    }

    public void previewPdf(String blobId) {
        view.attachments().previewPdf(blobId);
    }

    public void previewLocalPdf(String filename, String base64, String requestId, String message) {
        view.attachments().previewLocalPdf(filename, base64, requestId, message);
    }

    public void openPdf(String blobId) {
        view.attachments().openPdf(blobId);
    }

    public void downloadAttachment(String blobId) {
        view.attachments().downloadAttachment(blobId);
    }

    public void startCall(String type) {
        view.calls().startCall(type);
    }

    public void acceptCall(String callId) {
        view.calls().acceptCall(callId);
    }

    public void rejectCall(String callId) {
        view.calls().rejectCall(callId);
    }

    public void endCall() {
        view.calls().endCall();
    }

    public void startGroupCall(String type) {
        view.calls().startGroupCall(type);
    }

    public void acceptGroupCall(String callId) {
        view.calls().acceptGroupCall(callId);
    }

    public void declineGroupCall(String callId) {
        view.calls().declineGroupCall(callId);
    }

    public void leaveGroupCall() {
        view.calls().leaveGroupCall();
    }

    public void endGroupCall() {
        view.calls().endGroupCall();
    }

    public void logout() {
        view.logout();
    }
}
