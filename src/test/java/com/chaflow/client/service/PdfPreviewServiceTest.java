package com.chaflow.client.service;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PdfPreviewServiceTest {
    public static byte[] document(int pages, String password) throws Exception {
        try (PDDocument pdf = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage(new PDRectangle(600, 800));
                pdf.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(pdf, page)) {
                    content.setNonStrokingColor(96 / 255f, 66 / 255f, 206 / 255f);
                    content.addRect(30, 400, 540, 320);
                    content.fill();
                }
            }
            if (password != null) pdf.protect(new StandardProtectionPolicy("owner-secret", password, new AccessPermission()));
            pdf.save(output);
            return output.toByteArray();
        }
    }

    private static Map<String, Object> response(byte[] bytes) {
        return Map.of("data", Base64.getEncoder().encodeToString(bytes));
    }

    @Test void rasterizesRealContentAndCountsOneOrSeveralPagesWithoutEnlarging() throws Exception {
        for (int pages : new int[]{1, 3}) {
            byte[] bytes = document(pages, null);
            try (PdfPreviewService service = new PdfPreviewService(id -> response(bytes))) {
                var result = service.thumbnail(1).get(10, TimeUnit.SECONDS);
                assertEquals(pages, result.pages());
                BufferedImage image = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(result.pngBase64())));
                assertEquals(288, image.getWidth());
                assertEquals(384, image.getHeight());
                assertNotEquals(image.getRGB(0, 0), image.getRGB(100, 100), "The preview must contain the actual page drawing");
                assertEquals(pages, service.page(1, pages - 1).get(10, TimeUnit.SECONDS).pages());
            }
        }
    }

    @Test void rejectsCorruptDisguisedEmptyAndProtectedDocumentsWithoutInventingPages() throws Exception {
        for (byte[] bytes : new byte[][]{"not a PDF".getBytes(), "%PDF-broken".getBytes(),
                document(0, null), document(1, "secret"), document(1, ""), new byte[PdfPreviewService.MAX_BYTES + 1]}) {
            try (PdfPreviewService service = new PdfPreviewService(id -> response(bytes))) {
                assertThrows(java.util.concurrent.ExecutionException.class, () -> service.thumbnail(1).get(10, TimeUnit.SECONDS));
            }
        }
    }

    @Test void deduplicatesInflightAndCachedRequestsAndDoesNotRunOnCallerThread() throws Exception {
        byte[] bytes = document(2, null);
        AtomicInteger downloads = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        try (PdfPreviewService service = new PdfPreviewService(id -> {
            assertEquals("chatflow-pdf-preview", Thread.currentThread().getName());
            downloads.incrementAndGet();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException error) { throw new java.io.IOException(error); }
            return response(bytes);
        })) {
            var first = service.thumbnail(1);
            assertSame(first, service.thumbnail(1));
            release.countDown();
            first.get(10, TimeUnit.SECONDS);
            service.thumbnail(1).get(10, TimeUnit.SECONDS);
            service.page(1, 1).get(10, TimeUnit.SECONDS);
            assertEquals(1, downloads.get());
        }
    }

    @Test void boundsCacheAndIsolatesSessionsAndSuppressesRepeatedNetworkFailures() throws Exception {
        byte[] bytes = document(1, null);
        AtomicInteger downloads = new AtomicInteger();
        try (PdfPreviewService service = new PdfPreviewService(id -> {
            downloads.incrementAndGet(); return response(bytes);
        })) {
            for (int id = 1; id <= 17; id++) service.thumbnail(id).get(10, TimeUnit.SECONDS);
            service.thumbnail(1).get(10, TimeUnit.SECONDS);
            assertEquals(18, downloads.get(), "Oldest cache entry must be evicted");
        }
        try (PdfPreviewService service = new PdfPreviewService(id -> {
            downloads.incrementAndGet(); throw new java.io.IOException("private server detail");
        })) {
            for (int i = 0; i < 2; i++) {
                var failure = assertThrows(java.util.concurrent.ExecutionException.class,
                        () -> service.thumbnail(1).get(10, TimeUnit.SECONDS));
                assertFalse(failure.getCause().getMessage().contains("private server detail"));
            }
            assertEquals(21, downloads.get(), "Initial request plus exactly two retries, then cached failure");
        }
    }

    @Test void retriesTemporaryFailureAndPreservesDenialCause() throws Exception {
        byte[] bytes = document(1, null);
        AtomicInteger calls = new AtomicInteger();
        try (PdfPreviewService service = new PdfPreviewService(id -> {
            if (calls.incrementAndGet() < 3) throw new java.net.SocketTimeoutException("internal");
            return response(bytes);
        })) {
            assertEquals(1, service.thumbnail(1).get(10, TimeUnit.SECONDS).pages());
            assertEquals(3, calls.get());
            service.invalidate(1);
            var error = assertThrows(java.util.concurrent.ExecutionException.class, () -> service.thumbnail(1).get());
            assertEquals(PdfPreviewService.Failure.DENIED, ((PdfPreviewService.PreviewException) error.getCause()).kind());
            assertEquals(3, calls.get());
        }
        var denied = new com.chaflow.client.SocketClient.ServerException("denied");
        AtomicInteger refused = new AtomicInteger();
        try (PdfPreviewService service = new PdfPreviewService(id -> { refused.incrementAndGet(); throw denied; })) {
            var error = assertThrows(java.util.concurrent.ExecutionException.class, () -> service.thumbnail(1).get());
            assertSame(denied, error.getCause().getCause());
            assertEquals(1, refused.get());
        }
    }

    @Test void cancellationAndNewSessionDoNotReusePreviousUserData() throws Exception {
        byte[] bytes = document(1, null);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        PdfPreviewService service = new PdfPreviewService(id -> {
            calls.incrementAndGet(); entered.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException error) { throw new java.io.IOException(error); }
            return response(bytes);
        });
        var pending = service.thumbnail(1);
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        service.cancelThumbnails();
        assertTrue(pending.isCancelled());
        service.close(); release.countDown();
        assertTrue(service.thumbnail(1).isCompletedExceptionally());
        try (PdfPreviewService otherUser = new PdfPreviewService(id -> { calls.incrementAndGet(); return response(bytes); })) {
            assertEquals(1, otherUser.thumbnail(1).get(10, TimeUnit.SECONDS).pages());
        }
        assertEquals(2, calls.get());
    }

    @Test void boundsQueueAndRejectsNewWorkAfterClose() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        PdfPreviewService service = new PdfPreviewService(id -> {
            started.countDown();
            try { release.await(); } catch (InterruptedException error) { throw new java.io.IOException(error); }
            return response(new byte[0]);
        });
        try {
            service.thumbnail(1);
            assertTrue(started.await(5, TimeUnit.SECONDS));
            for (int id = 2; id <= 33; id++) service.thumbnail(id);
            assertTrue(service.thumbnail(34).isCompletedExceptionally());
        } finally { service.close(); release.countDown(); }
        assertTrue(service.thumbnail(1).isCompletedExceptionally());
    }

    @Test void localDraftRendersSeveralPagesAndClosesWithoutNetwork() throws Exception {
        String data = Base64.getEncoder().encodeToString(document(3, null));
        PdfPreviewService local = PdfPreviewService.local(data);
        try {
            assertEquals(3, local.page(1, 0).get(10, TimeUnit.SECONDS).pages());
            var last = local.page(1, 2).get(10, TimeUnit.SECONDS);
            assertEquals(3, last.pages());
            assertNotNull(ImageIO.read(new ByteArrayInputStream(last.png())));
            assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> local.page(1, 3).get(10, TimeUnit.SECONDS));
        } finally { local.close(); }
        assertTrue(local.page(1, 0).isCompletedExceptionally());
    }

    @Test void localDraftValidatesBytesAndReportsProtectedDocuments() throws Exception {
        assertThrows(java.io.IOException.class, () -> PdfPreviewService.local("not base64"));
        assertThrows(java.io.IOException.class, () -> PdfPreviewService.local(
                Base64.getEncoder().encodeToString("not a PDF".getBytes())));
        try (PdfPreviewService local = PdfPreviewService.local(
                Base64.getEncoder().encodeToString(document(1, "secret")))) {
            var error = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> local.page(1, 0).get(10, TimeUnit.SECONDS));
            assertEquals(PdfPreviewService.Failure.PROTECTED,
                    ((PdfPreviewService.PreviewException) error.getCause()).kind());
        }
    }
}
