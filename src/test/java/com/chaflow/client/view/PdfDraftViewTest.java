package com.chaflow.client.view;

import com.chaflow.client.service.PdfPreviewService;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.TextArea;
import javafx.scene.image.ImageView;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

/** Local desktop only: no server, database, .env or uploads. */
@EnabledIfSystemProperty(named = "chatflow.pdfDraftUiTests", matches = "true")
class PdfDraftViewTest {
    @BeforeAll static void start() throws Exception {
        var ready = new java.util.concurrent.CountDownLatch(1);
        Platform.startup(() -> { Platform.setImplicitExit(false); ready.countDown(); });
        assertTrue(ready.await(10, TimeUnit.SECONDS));
    }
    @AfterAll static void stop() { Platform.exit(); }
    private static <T> T fx(Callable<T> work) throws Exception {
        FutureTask<T> task = new FutureTask<>(work);
        Platform.runLater(task);
        return task.get(10, TimeUnit.SECONDS);
    }
    private static Button button(Stage stage, String text) {
        return stage.getScene().getRoot().lookupAll(".button").stream()
                .filter(node -> node instanceof Button b && text.equals(b.getText()))
                .map(node -> (Button) node).findFirst().orElseThrow();
    }
    private static void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!fx(condition)) {
            if (System.nanoTime() > deadline) fail("PDF window did not become ready");
            Thread.sleep(30);
        }
    }
    @Test void localWindowNavigatesZoomsAndConfirmsOnlyOnce() throws Exception {
        String encoded;
        try (PDDocument pdf = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            pdf.addPage(new PDPage()); pdf.addPage(new PDPage());
            pdf.save(out); encoded = Base64.getEncoder().encodeToString(out.toByteArray());
        }
        AtomicInteger sends = new AtomicInteger();
        AtomicReference<String> caption = new AtomicReference<>();
        PdfPreviewService local = PdfPreviewService.local(encoded);
        PdfDocumentView view = fx(() -> {
            PdfDocumentView draft = new PdfDocumentView(null, local, 1, "document.pdf", "brouillon",
                    text -> { sends.incrementAndGet(); caption.set(text); });
            draft.show(); return draft;
        });
        Stage stage = fx(() -> (Stage) Window.getWindows().stream().filter(Window::isShowing).findFirst().orElseThrow());
        try {
            await(() -> !button(stage, "Envoyer").isDisable());
            assertEquals(0, sends.get());
            double width = fx(() -> ((ImageView) stage.getScene().lookup(".image-view")).getFitWidth());
            fx(() -> { button(stage, "+").fire(); return null; });
            assertTrue(fx(() -> ((ImageView) stage.getScene().lookup(".image-view")).getFitWidth()) > width);
            fx(() -> { button(stage, "Page suivante").fire(); return null; });
            await(() -> button(stage, "Page suivante").isDisable() && !button(stage, "Page précédente").isDisable());
            fx(() -> {
                ((TextArea) stage.getScene().lookup(".text-area")).setText("Message PDF");
                button(stage, "Envoyer").fire(); button(stage, "Envoyer").fire(); return null;
            });
            assertEquals(1, sends.get()); assertEquals("Message PDF", caption.get());
            assertTrue(local.page(1, 0).isCompletedExceptionally());
        } finally { fx(() -> { view.close(); return null; }); }

        PdfPreviewService second = PdfPreviewService.local(encoded);
        fx(() -> {
            PdfDocumentView draft = new PdfDocumentView(null, second, 1, "annule.pdf", "", text -> sends.incrementAndGet());
            draft.show(); draft.close(); return null;
        });
        assertEquals(1, sends.get());
        assertTrue(second.page(1, 0).isCompletedExceptionally());
    }
}
