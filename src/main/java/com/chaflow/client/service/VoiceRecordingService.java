package com.chaflow.client.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import javax.sound.sampled.*;

/** Owns one microphone capture; transfer and UI remain in their existing layers. */
public final class VoiceRecordingService implements AutoCloseable {
    static final AudioFormat FORMAT = new AudioFormat(16000, 16, 1, true, false);
    private static final int MAX_PCM = 12 * 1024 * 1024 - 44;
    private final Supplier<TargetDataLine> source;
    private Session session;
    private boolean closed;
    public record Clip(byte[] wav, double seconds) { }
    private static final class Session {
        volatile TargetDataLine line;
        volatile boolean stopped, cancelled;
        final CompletableFuture<Void> released = new CompletableFuture<>();
        final CompletableFuture<Clip> result = new CompletableFuture<>();
    }
    public VoiceRecordingService() {
        this(() -> {
            try { return (TargetDataLine) AudioSystem.getLine(new DataLine.Info(TargetDataLine.class, FORMAT)); }
            catch (LineUnavailableException error) { throw new IllegalStateException("Microphone indisponible.", error); }
        });
    }
    VoiceRecordingService(Supplier<TargetDataLine> source) { this.source = source; }
    public synchronized CompletableFuture<Clip> start(Runnable opened) {
        if (closed || session != null) throw new IllegalStateException("Enregistrement indisponible.");
        Session current = new Session(); session = current;
        Thread.ofPlatform().daemon().name("chatflow-voice-capture").start(() -> capture(current, opened));
        return current.result;
    }
    private void capture(Session current, Runnable opened) {
        try {
            TargetDataLine line = source.get(); current.line = line;
            if (current.cancelled) return;
            line.open(FORMAT, 4096);
            if (current.cancelled || current.stopped) return;
            line.start(); opened.run();
            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            while (!current.stopped && !current.cancelled) {
                int count;
                try { count = line.read(buffer, 0, buffer.length); }
                catch (IllegalArgumentException stopped) { if (current.stopped) break; throw stopped; }
                if (count <= 0) break;
                if (pcm.size() + count > MAX_PCM) throw new IllegalStateException("Limite de 12 Mo atteinte.");
                pcm.write(buffer, 0, count);
            }
            if (current.cancelled) return;
            byte[] raw = pcm.toByteArray();
            if (raw.length < 1600) throw new IllegalStateException("Enregistrement trop court ou vide.");
            try (AudioInputStream audio = new AudioInputStream(new ByteArrayInputStream(raw), FORMAT, raw.length / 2);
                 ByteArrayOutputStream output = new ByteArrayOutputStream(raw.length + 44)) {
                AudioSystem.write(audio, AudioFileFormat.Type.WAVE, output);
                current.result.complete(new Clip(output.toByteArray(), raw.length / 32000.0));
            }
        } catch (Exception error) { current.result.completeExceptionally(error); }
        finally {
            if (current.line != null) current.line.close();
            synchronized (this) { if (session == current) session = null; }
            if (!current.result.isDone()) current.result.cancel(false);
            current.released.complete(null);
        }
    }
    public synchronized CompletableFuture<Void> released() { return session == null ? CompletableFuture.completedFuture(null) : session.released; }
    public synchronized void stop() {
        if (session == null) throw new IllegalStateException("Aucun enregistrement en cours.");
        session.stopped = true; release(session);
    }
    public synchronized void cancel() {
        if (session == null) return;
        session.cancelled = true; session.result.cancel(false); release(session);
    }
    private static void release(Session current) {
        Thread.ofVirtual().start(() -> { if (current.line != null) { current.line.stop(); current.line.close(); } });
    }
    @Override public synchronized void close() { closed = true; cancel(); }
}
