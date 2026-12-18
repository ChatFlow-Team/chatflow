package com.chaflow.client.service;

import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.stage.Window;

import java.util.Optional;

/** Requests explicit in-app consent before opening local audio/video devices. */
public final class MediaPermissionService {
    private MediaPermissionService() { }

    /** Must be called on the JavaFX Application Thread. */
    public static boolean request(Window owner, boolean video) {
        Alert prompt = new Alert(Alert.AlertType.CONFIRMATION);
        prompt.setTitle(video ? "Autorisation caméra et microphone" : "Autorisation microphone");
        prompt.setHeaderText(video
                ? "ChatFlow souhaite accéder à votre microphone et à votre caméra."
                : "ChatFlow souhaite accéder à votre microphone.");
        prompt.setContentText(video
                ? "Ces appareils seront utilisés uniquement pendant cet appel vidéo. Autorisez-vous leur utilisation ?"
                : "Votre microphone sera utilisé uniquement pendant cet appel audio. Autorisez-vous son utilisation ?");
        if (owner != null) prompt.initOwner(owner);
        prompt.getButtonTypes().setAll(ButtonType.YES, ButtonType.NO);
        Optional<ButtonType> choice = prompt.showAndWait();
        return choice.isPresent() && choice.get() == ButtonType.YES;
    }
}
