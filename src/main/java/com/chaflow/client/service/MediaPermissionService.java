package com.chaflow.client.service;

import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;
import javafx.stage.Modality;
import javafx.stage.StageStyle;
import javafx.stage.Window;

import java.util.prefs.Preferences;

/** Requests explicit in-app consent before opening local audio/video devices. */
public final class MediaPermissionService {
    private MediaPermissionService() { }

    private static final String FONT_FAMILY = loadFontFamily();

    private static String loadFontFamily() {
        String family = "Inter";
        for (String weight : new String[] { "Regular", "SemiBold", "Bold" }) {
            Font font = Font.loadFont(MediaPermissionService.class
                    .getResource("/web/Inter-" + weight + ".ttf").toExternalForm(), 14);
            if (font != null && "Regular".equals(weight)) family = font.getFamily();
        }
        return family;
    }

    /** Local outline artwork: no font glyphs or external icon dependency. */
    private static StackPane permissionIcon(boolean camera) {
        SVGPath path = new SVGPath();
        path.setContent(camera
                ? "M16 8 L22 4 L22 20 L16 16 M4 5 H14 Q16 5 16 7 V17 Q16 19 14 19 H4 Q2 19 2 17 V7 Q2 5 4 5 Z"
                : "M9 5 A3 3 0 0 1 15 5 V11 A3 3 0 0 1 9 11 Z "
                  + "M5 10 V11 A7 7 0 0 0 19 11 V10 M12 18 V22 M8 22 H16");
        path.getStyleClass().add("permission-icon-path");
        Group icon = new Group(path);
        icon.setScaleX(1.35);
        icon.setScaleY(1.35);
        StackPane badge = new StackPane(icon);
        badge.getStyleClass().add("permission-icon-badge");
        badge.setAccessibleText(camera ? "Caméra" : "Microphone");
        return badge;
    }

    /**
     * Must be called on the JavaFX Application Thread. Closing means refusal.
     * An acceptance is remembered per account on this computer; a refusal is asked again.
     */
    public static boolean request(Window owner, boolean video, long userId) {
        Preferences consent = Preferences.userNodeForPackage(MediaPermissionService.class);
        String microphoneKey = "microphone." + userId;
        String cameraKey = "camera." + userId;
        if (consent.getBoolean(microphoneKey, false)
                && (!video || consent.getBoolean(cameraKey, false))) return true;
        boolean allowed = prompt(owner, video);
        if (allowed) {
            consent.putBoolean(microphoneKey, true);
            if (video) consent.putBoolean(cameraKey, true);
        }
        return allowed;
    }

    private static boolean prompt(Window owner, boolean video) {
        Dialog<ButtonType> prompt = new Dialog<>();
        prompt.initStyle(StageStyle.TRANSPARENT);
        if (owner != null) {
            prompt.initOwner(owner);
            prompt.initModality(Modality.WINDOW_MODAL);
        } else prompt.initModality(Modality.APPLICATION_MODAL);
        prompt.setTitle(video ? "Autorisation caméra et microphone" : "Autorisation microphone");
        HBox icons = new HBox(12, permissionIcon(false));
        if (video) icons.getChildren().add(permissionIcon(true));
        icons.setAlignment(Pos.CENTER);
        Label title = new Label(video ? "Autoriser la caméra et le microphone ?" : "Autoriser le microphone ?");
        title.getStyleClass().add("permission-title");
        title.setWrapText(true);
        title.setTextAlignment(TextAlignment.CENTER);
        title.setAlignment(Pos.CENTER);
        title.setMaxWidth(Double.MAX_VALUE);
        Label description = new Label(video
                ? "ChatFlow utilisera votre caméra et votre microphone uniquement pendant vos appels. Votre choix sera mémorisé."
                : "ChatFlow utilisera votre microphone uniquement pendant vos appels. Votre choix sera mémorisé.");
        description.setWrapText(true);
        description.setTextAlignment(TextAlignment.CENTER);
        description.setAlignment(Pos.CENTER);
        description.setMaxWidth(Double.MAX_VALUE);
        VBox content = new VBox(16, icons, title, description);
        content.setAlignment(Pos.CENTER);
        content.setFillWidth(true);
        content.setMaxWidth(Double.MAX_VALUE);
        prompt.getDialogPane().setMinWidth(400);
        prompt.getDialogPane().setPrefWidth(400);
        prompt.getDialogPane().setMaxWidth(400);
        prompt.getDialogPane().setStyle("-fx-font-family: '" + FONT_FAMILY + "';");
        prompt.getDialogPane().setContent(content);
        ButtonType refuse = new ButtonType("Refuser", ButtonBar.ButtonData.CANCEL_CLOSE);
        ButtonType allow = new ButtonType("Autoriser", ButtonBar.ButtonData.OK_DONE);
        prompt.getDialogPane().getButtonTypes().setAll(refuse, allow);
        prompt.getDialogPane().getStyleClass().add("permission-dialog");
        prompt.getDialogPane().getStylesheets().add(MediaPermissionService.class
                .getResource("/com/chaflow/client/calls.css").toExternalForm());
        ButtonBar buttonBar = (ButtonBar) prompt.getDialogPane().lookup(".button-bar");
        buttonBar.setButtonOrder("CO");
        buttonBar.setButtonMinWidth(164);
        for (ButtonType type : new ButtonType[] { refuse, allow }) {
            Button button = (Button) prompt.getDialogPane().lookupButton(type);
            button.setMinWidth(164);
            button.setPrefWidth(164);
            button.setMaxWidth(164);
            button.setMinHeight(44);
            button.setPrefHeight(44);
        }
        prompt.getDialogPane().lookupButton(allow).getStyleClass().add("permission-allow");
        prompt.setOnShown(event -> {
            prompt.getDialogPane().getScene().setFill(javafx.scene.paint.Color.TRANSPARENT);
            prompt.getDialogPane().lookupButton(refuse).requestFocus();
        });
        return prompt.showAndWait().filter(allow::equals).isPresent();
    }
}
