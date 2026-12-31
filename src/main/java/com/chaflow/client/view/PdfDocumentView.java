package com.chaflow.client.view;

import com.chaflow.client.service.PdfPreviewService;
import java.io.ByteArrayInputStream;
import java.util.function.Consumer;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;

/** Shared raster document window, optionally confirming a local attachment before sending. */
final class PdfDocumentView {
    private final Stage stage = new Stage();
    private final ImageView image = new ImageView();
    private final Label status = new Label();
    private final Button previous = new Button("Page précédente");
    private final Button next = new Button("Page suivante");
    private final PdfPreviewService service;
    private final long blobId;
    private record Prepared(int pages, Image image) { }
    private int index;
    private int pages;
    private long revision;
    private final Button send = new Button("Envoyer");
    private boolean sending;
    private double zoom = 1;
    private final javafx.beans.property.DoubleProperty scale = new javafx.beans.property.SimpleDoubleProperty(1);
    private final Button retry = new Button("Réessayer");

    PdfDocumentView(Window owner, PdfPreviewService service, long blobId) {
        this(owner, service, blobId, null, null, null);
    }

    PdfDocumentView(Window owner, PdfPreviewService service, long blobId,
                    String filename, String message, Consumer<String> confirm) {
        this.service = service;
        this.blobId = blobId;
        if (owner != null) stage.initOwner(owner);
        boolean draft = confirm != null;
        if (draft && owner != null) stage.initModality(Modality.WINDOW_MODAL);
        stage.setTitle(draft ? "Avant envoi · " + filename : "Document PDF · ChatFlow");
        image.setPreserveRatio(true);
        ScrollPane scroll = new ScrollPane(image);
        scroll.setPannable(true);
        image.fitWidthProperty().bind(scroll.widthProperty().subtract(24).multiply(scale));
        Button smaller = new Button("−");
        Button larger = new Button("+");
        Label zoomLabel = new Label("100 %");
        smaller.setAccessibleText("Réduire le zoom");
        larger.setAccessibleText("Agrandir le zoom");
        smaller.setOnAction(event -> { zoom = Math.max(.5, zoom - .25); scale.set(zoom); zoomLabel.setText(Math.round(zoom * 100) + " %"); });
        larger.setOnAction(event -> { zoom = Math.min(3, zoom + .25); scale.set(zoom); zoomLabel.setText(Math.round(zoom * 100) + " %"); });
        Button close = new Button("Fermer");
        close.setOnAction(event -> close());
        Label title = new Label(draft ? filename : "Document PDF");
        title.setWrapText(true);
        title.setMinWidth(0);
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, javafx.scene.layout.Priority.ALWAYS);
        HBox heading = new HBox(12, title, smaller, zoomLabel, larger, close);
        heading.setAlignment(Pos.CENTER);
        HBox navigation = new HBox(12, previous, status, next, retry);
        navigation.setAlignment(Pos.CENTER);
        BorderPane root = new BorderPane(scroll);
        root.setTop(heading);
        if (draft) {
            TextArea caption = new TextArea(message == null ? "" : message);
            caption.setPromptText("Ajouter un message (facultatif)");
            caption.setAccessibleText("Message accompagnant le PDF");
            caption.setPrefRowCount(2);
            caption.setWrapText(true);
            send.setDisable(true);
            send.setOnAction(event -> {
                if (sending || send.isDisable()) return;
                sending = true;
                send.setDisable(true);
                confirm.accept(caption.getText());
                close();
            });
            VBox footer = new VBox(10, navigation, caption, send);
            footer.setAlignment(Pos.CENTER_RIGHT);
            root.setBottom(footer);
        } else root.setBottom(navigation);
        root.setStyle("-fx-background-color: #f6f7fb; -fx-padding: 16; -fx-font-family: Arial; -fx-accent: #6042ce; -fx-focus-color: #6042ce;");
        send.setStyle("-fx-background-color: #6042ce; -fx-text-fill: white; -fx-font-weight: bold; -fx-padding: 10 28;");
        Rectangle2D screenBounds = owner == null
                ? Screen.getPrimary().getVisualBounds()
                : Screen.getScreensForRectangle(owner.getX(), owner.getY(), owner.getWidth(), owner.getHeight())
                        .stream().findFirst().orElse(Screen.getPrimary()).getVisualBounds();
        double sceneWidth = Math.min(920, screenBounds.getWidth() - 48);
        double sceneHeight = Math.min(700, screenBounds.getHeight() - 48);
        stage.setScene(new Scene(root, sceneWidth, sceneHeight));
        stage.setX(screenBounds.getMinX() + (screenBounds.getWidth() - sceneWidth) / 2);
        stage.setY(screenBounds.getMinY() + (screenBounds.getHeight() - sceneHeight) / 2);
        previous.setOnAction(event -> load(index - 1));
        next.setOnAction(event -> load(index + 1));
        retry.setVisible(false);
        stage.setOnHidden(event -> { revision++; service.cancelPages(blobId); image.setImage(null); if (draft) service.close(); });
    }

    void show() { stage.show(); load(0); }
    void close() { stage.close(); }

    private void load(int page) {
        long request = ++revision;
        retry.setVisible(false);
        retry.setOnAction(event -> load(page));
        previous.setDisable(true);
        next.setDisable(true);
        status.setText("Chargement…");
        service.page(blobId, page).thenApplyAsync(result -> new Prepared(result.pages(),
                new Image(new ByteArrayInputStream(result.png())))).whenComplete((result, error) -> Platform.runLater(() -> {
            if (!stage.isShowing() || request != revision) return;
            if (error != null) {
                status.setText(PdfPreviewService.failure(error).getMessage());
                retry.setVisible(true);
                send.setDisable(sending);
                next.setDisable(pages == 0 || index + 1 >= pages);
                previous.setDisable(index == 0);
                return;
            }
            index = page;
            pages = result.pages();
            send.setDisable(sending);
            image.setImage(result.image());
            status.setText((index + 1) + " / " + pages);
            previous.setDisable(index == 0);
            next.setDisable(index + 1 >= pages);
        }));
    }
}
