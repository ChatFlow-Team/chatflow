package com.chaflow.client.service;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.ScratchFile;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;

/** Session-scoped, authenticated PDF retrieval and rasterization, off the UI/network executor. */
public final class PdfPreviewService implements AutoCloseable {
    public static final int MAX_BYTES = 12 * 1024 * 1024;
    private static final int CACHE_BYTES = 24 * 1024 * 1024;
    private static final int CACHE_ENTRIES = 16;
    private static final long FAILURE_TTL = Duration.ofSeconds(30).toNanos();

    @FunctionalInterface
    public interface Download {
        Map<String, Object> fetch(long blobId) throws IOException;
    }

    /** PNG only: no filename, local path, token or PDF content enters the WebView. */
    public record Preview(int pages, byte[] png) {
        public Preview { png = png.clone(); }
        @Override public byte[] png() { return png.clone(); }
        public String pngBase64() { return Base64.getEncoder().encodeToString(png); }
    }
    public enum Failure { NETWORK, TIMEOUT, INVALID, PROTECTED, DENIED, BUSY, INTERNAL }
    public static final class PreviewException extends IOException {
        private final Failure kind;
        PreviewException(Failure kind, Throwable cause) {
            super(switch (kind) {
                case NETWORK -> "Connexion indisponible. Réessayez.";
                case TIMEOUT -> "Le serveur ne répond pas. Réessayez.";
                case INVALID -> "Document PDF invalide ou hors limites.";
                case PROTECTED -> "Document PDF protégé : aperçu indisponible.";
                case DENIED -> "Document introuvable ou accès refusé.";
                case BUSY -> "Trop d’aperçus en attente. Réessayez.";
                case INTERNAL -> "Impossible de préparer cet aperçu.";
            }, cause);
            this.kind = kind;
        }
        public Failure kind() { return kind; }
    }
    public static PreviewException failure(Throwable error) {
        while (error instanceof java.util.concurrent.CompletionException && error.getCause() != null) error = error.getCause();
        if (error instanceof PreviewException known) return known;
        return new PreviewException(Failure.INTERNAL, error);
    }
    public synchronized void cancelThumbnails() {
        pending.forEach((key, future) -> { if (key.thumbnail()) future.cancel(false); });
        pending.entrySet().removeIf(entry -> entry.getKey().thumbnail());
    }
    public synchronized void cancelPages(long id) {
        pending.forEach((key, future) -> { if (key.id() == id && !key.thumbnail()) future.cancel(false); });
        pending.entrySet().removeIf(entry -> entry.getKey().id() == id && !entry.getKey().thumbnail());
    }
    public synchronized void invalidateAll() {
        denied.addAll(cache.keySet());
        pending.keySet().forEach(key -> denied.add(key.id()));
        cache.clear();
    }
    public synchronized void invalidate(long id) {
        cache.remove(id);
        denied.add(id);
    }

    private record Key(long id, int page, boolean thumbnail) { }
    private record Cached(byte[] pdf, Preview thumbnail, long failedAt, PreviewException failure) {
        int weight() { return pdf.length + (thumbnail == null ? 0 : thumbnail.png.length); }
    }

    private final Download download;
    private volatile byte[] localPdf;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32), task -> {
                Thread thread = new Thread(task, "chatflow-pdf-preview");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    private final Map<Key, CompletableFuture<Preview>> pending = new LinkedHashMap<>();
    private final LinkedHashMap<Long, Cached> cache = new LinkedHashMap<>(16, .75f, true);
    private volatile boolean closed;
    private final java.util.Set<Long> denied = new java.util.HashSet<>();

    public PdfPreviewService(Download download) {
        this.download = Objects.requireNonNull(download);
        this.localPdf = null;
    }

    /** Isolated local draft: reuses the renderer without any network retrieval. */
    public static PdfPreviewService local(String base64) throws IOException {
        return new PdfPreviewService(read(Map.of("data", base64)));
    }

    private PdfPreviewService(byte[] pdf) {
        this.download = null;
        this.localPdf = pdf;
    }

    public CompletableFuture<Preview> thumbnail(long blobId) { return request(blobId, 0, true); }
    public CompletableFuture<Preview> page(long blobId, int index) { return request(blobId, index, false); }

    private synchronized CompletableFuture<Preview> request(long id, int page, boolean thumbnail) {
        if (closed || id <= 0 || page < 0) return CompletableFuture.failedFuture(unavailable());
        if (denied.contains(id)) return CompletableFuture.failedFuture(new PreviewException(Failure.DENIED, null));
        Key key = new Key(id, page, thumbnail);
        CompletableFuture<Preview> existing = pending.get(key);
        if (existing != null) return existing;
        CompletableFuture<Preview> future = new CompletableFuture<>();
        pending.put(key, future);
        try {
            worker.execute(() -> {
                try {
                    if (future.isCancelled() || closed) return;
                    Preview result = load(key);
                    synchronized (this) {
                        if (denied.contains(id)) throw new PreviewException(Failure.DENIED, null);
                    }
                    future.complete(result);
                }
                catch (Exception error) { future.completeExceptionally(failure(error)); }
                finally { synchronized (this) { pending.remove(key, future); } }
            });
        } catch (RejectedExecutionException error) {
            pending.remove(key);
            future.completeExceptionally(new PreviewException(Failure.BUSY, error));
        }
        return future;
    }

    private Preview load(Key key) throws IOException {
        Cached cached;
        synchronized (this) { cached = cache.get(key.id()); }
        if (cached != null && cached.failedAt() != 0) {
            if ((cached.failure().kind() != Failure.NETWORK && cached.failure().kind() != Failure.TIMEOUT)
                    || System.nanoTime() - cached.failedAt() < FAILURE_TTL) throw cached.failure();
            cached = null;
        }
        if (cached != null && key.thumbnail()) return cached.thumbnail();
        try {
            byte[] pdf = cached == null ? (download == null ? localPdf : read(fetch(key.id()))) : cached.pdf();
            if (closed || Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            Preview preview = render(pdf, key.page(), key.thumbnail() ? 384 : 1400);
            if (cached == null) {
                Preview thumbnail = key.thumbnail() ? preview : render(pdf, 0, 384);
                remember(key.id(), new Cached(pdf, thumbnail, 0, null));
            }
            return preview;
        } catch (IOException | RuntimeException error) {
            if (cached == null) remember(key.id(), new Cached(new byte[0], null, System.nanoTime(), failure(error)));
            throw error instanceof PreviewException known ? known : new PreviewException(Failure.INTERNAL, error);
        }
    }

    private Map<String, Object> fetch(long id) throws IOException {
        for (int attempt = 0; ; attempt++) {
            if (closed || Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            try { return download.fetch(id); }
            catch (com.chaflow.client.SocketClient.ServerException error) {
                invalidate(id);
                throw new PreviewException(Failure.DENIED, error);
            } catch (IOException error) {
                if (attempt == 2) throw new PreviewException(error instanceof java.net.SocketTimeoutException ? Failure.TIMEOUT : Failure.NETWORK, error);
                try { Thread.sleep(250L << attempt); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new java.util.concurrent.CancellationException(); }
            }
        }
    }

    private static byte[] read(Map<String, Object> response) throws IOException {
        String encoded = Objects.toString(response.get("data"), "");
        if (encoded.length() > ((MAX_BYTES + 2) / 3) * 4) throw unavailable();
        byte[] bytes;
        try { bytes = Base64.getDecoder().decode(encoded); }
        catch (IllegalArgumentException error) { throw new PreviewException(Failure.INVALID, error); }
        if (bytes.length > MAX_BYTES || bytes.length < 5 || bytes[0] != '%' || bytes[1] != 'P'
                || bytes[2] != 'D' || bytes[3] != 'F' || bytes[4] != '-') throw unavailable();
        return bytes;
    }

    private static Preview render(byte[] pdf, int index, int edge) throws IOException {
        try (ScratchFile streams = ScratchFile.getMainMemoryOnlyInstance(16L * 1024 * 1024);
             PDDocument document = Loader.loadPDF(pdf, "", null, null, () -> streams)) {
            int pages = document.getNumberOfPages();
            // Protected PDFs (including those with an empty user password) stay download-only.
            if (document.isEncrypted()) throw new PreviewException(Failure.PROTECTED, null);
            if (pages < 1 || index >= pages) throw unavailable();
            PDRectangle box = document.getPage(index).getCropBox();
            float longest = Math.max(box.getWidth(), box.getHeight());
            if (!Float.isFinite(longest) || longest <= 0 || longest > 100_000
                    || box.getWidth() <= 0 || box.getHeight() <= 0) throw unavailable();
            PDFRenderer renderer = new PDFRenderer(document);
            renderer.setSubsamplingAllowed(true);
            // Never enlarge small pages. Raster output is at most edge x edge pixels.
            BufferedImage image = renderer.renderImage(index, Math.min(1, edge / longest), ImageType.RGB);
            try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                ImageIO.write(image, "png", output);
                if (output.size() > 3 * 1024 * 1024) throw unavailable();
                return new Preview(pages, output.toByteArray());
            } finally { image.flush(); }
        } catch (org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException error) {
            throw new PreviewException(Failure.PROTECTED, error);
        } catch (PreviewException error) { throw error; }
        catch (IOException error) { throw new PreviewException(Failure.INVALID, error); }
    }

    private synchronized void remember(long id, Cached value) {
        if (closed || denied.contains(id)) return;
        cache.put(id, value);
        while (cache.size() > CACHE_ENTRIES || cache.values().stream().mapToInt(Cached::weight).sum() > CACHE_BYTES) {
            cache.remove(cache.keySet().iterator().next());
        }
    }

    private static PreviewException unavailable() { return new PreviewException(Failure.INVALID, null); }

    @Override public synchronized void close() {
        closed = true;
        worker.shutdownNow();
        pending.values().forEach(future -> future.cancel(false));
        pending.clear();
        cache.clear();
        localPdf = null;
        denied.clear();
    }
}
