package com.chaflow.client.view;

import com.chaflow.client.service.PdfPreviewService;
import java.io.ByteArrayInputStream;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.stage.Stage;
import javafx.stage.Window;

/** Read-only document window: navigation through raster pages, no embedded PDF actions. */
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
    private final Button retry = new Button("Réessayer");

    PdfDocumentView(Window owner, PdfPreviewService service, long blobId) {
        this.service = service;
        this.blobId = blobId;
        if (owner != null) stage.initOwner(owner);
        stage.setTitle("Document PDF · ChatFlow");
        image.setPreserveRatio(true);
        ScrollPane scroll = new ScrollPane(image);
        scroll.setFitToWidth(true);
        image.fitWidthProperty().bind(scroll.widthProperty().subtract(24));
        HBox navigation = new HBox(12, previous, status, next, retry);
        navigation.setAlignment(Pos.CENTER);
        BorderPane root = new BorderPane(scroll);
        root.setBottom(navigation);
        stage.setScene(new Scene(root, 700, 720));
        previous.setOnAction(event -> load(index - 1));
        next.setOnAction(event -> load(index + 1));
        retry.setVisible(false);
        stage.setOnHidden(event -> { revision++; service.cancelPages(blobId); image.setImage(null); });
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
                next.setDisable(pages == 0 || index + 1 >= pages);
                previous.setDisable(index == 0);
                return;
            }
            index = page;
            pages = result.pages();
            image.setImage(result.image());
            status.setText((index + 1) + " / " + pages);
            previous.setDisable(index == 0);
            next.setDisable(index + 1 >= pages);
        }));
    }
}
