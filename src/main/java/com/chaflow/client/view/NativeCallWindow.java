package com.chaflow.client.view;

import dev.onvoid.webrtc.client.javafx.VideoView;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

/** JavaFX surface for native WebRTC media. No browser media APIs are used. */
public final class NativeCallWindow {
    private final Stage stage = new Stage();
    private final Label status = new Label("Préparation de l'appel…");
    private final VideoView remoteVideo = new VideoView();
    private final VideoView localVideo = new VideoView();
    private final StackPane remoteSurface = new StackPane(remoteVideo);
    private final StackPane localSurface = new StackPane(localVideo);

    public NativeCallWindow(Window owner, String callType, Runnable hangUp) {
        stage.setTitle("ChatFlow — " + ("VIDEO".equalsIgnoreCase(callType) ? "Appel vidéo" : "Appel audio"));
        stage.initModality(Modality.NONE);
        if (owner != null) stage.initOwner(owner);

        Label heading = new Label("ChatFlow • " + ("VIDEO".equalsIgnoreCase(callType) ? "Appel vidéo" : "Appel audio"));
        heading.setStyle("-fx-font-size: 18px; -fx-font-weight: bold; -fx-text-fill: white;");
        status.setStyle("-fx-text-fill: #cbd5e1; -fx-font-size: 13px;");

        remoteSurface.setMinSize(640, 360);
        remoteSurface.setStyle("-fx-background-color: #0f172a; -fx-background-radius: 16;");
        localSurface.setPrefSize(180, 120);
        localSurface.setMaxSize(180, 120);
        localSurface.setStyle("-fx-background-color: #1e293b; -fx-background-radius: 12; -fx-border-color: #64748b; -fx-border-radius: 12;");
        localSurface.setVisible("VIDEO".equalsIgnoreCase(callType));
        localSurface.setManaged(localSurface.isVisible());

        Label audioOnly = new Label("Appel audio\nLe microphone et les haut-parleurs sont actifs.");
        audioOnly.setStyle("-fx-text-fill: white; -fx-font-size: 18px; -fx-text-alignment: center; -fx-alignment: center; ");
        audioOnly.setVisible(!"VIDEO".equalsIgnoreCase(callType));
        audioOnly.setManaged(audioOnly.isVisible());

        StackPane media = new StackPane(remoteSurface, audioOnly);
        media.setAlignment(Pos.CENTER);
        StackPane.setAlignment(localSurface, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(localSurface, new Insets(0, 18, 18, 0));
        media.getChildren().add(localSurface);

        Button end = new Button("Terminer l'appel");
        end.setStyle("-fx-background-color: #dc2626; -fx-text-fill: white; -fx-font-weight: bold; -fx-background-radius: 18; -fx-padding: 10 22;");
        end.setOnAction(event -> hangUp.run());
        HBox controls = new HBox(end);
        controls.setAlignment(Pos.CENTER);

        VBox top = new VBox(6, heading, status);
        top.setPadding(new Insets(18));
        BorderPane root = new BorderPane();
        root.setTop(top);
        root.setCenter(media);
        root.setBottom(controls);
        root.setPadding(new Insets(8));
        root.setStyle("-fx-background-color: #020617;");
        BorderPane.setMargin(controls, new Insets(16));
        stage.setScene(new Scene(root, 760, 520));
        stage.setOnCloseRequest(event -> {
            event.consume();
            hangUp.run();
        });
    }

    public VideoView remoteVideo() { return remoteVideo; }
    public VideoView localVideo() { return localVideo; }
    public void show() { stage.show(); stage.toFront(); }
    public void setStatus(String value) { status.setText(value); }
    public void close() { if (stage.isShowing()) stage.close(); }
}
