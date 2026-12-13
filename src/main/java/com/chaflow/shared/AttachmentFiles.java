package com.chaflow.shared;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Writes a complete sibling temporary file before publishing a download. */
public final class AttachmentFiles {
    private AttachmentFiles() { }

    public static void save(Path target, byte[] bytes, boolean replace) throws IOException {
        save(target, replace, temporary -> Files.write(temporary, bytes));
    }

    static void save(Path target, boolean replace, ContentWriter content) throws IOException {
        Path destination = target.toAbsolutePath();
        Path temporary = Files.createTempFile(destination.getParent(), ".chatflow-", ".part");
        Throwable failure = null;
        try {
            content.write(temporary);
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Enregistrement annulé.");
            }
            if (replace) {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.move(temporary, destination);
            }
        } catch (IOException | RuntimeException | Error error) {
            failure = error;
            throw error;
        } finally {
            deleteIncomplete(temporary, failure);
        }
    }

    /** Keeps the original failure when removal of an owned incomplete file also fails. */
    public static void deleteIncomplete(Path path, Throwable failure) throws IOException {
        try {
            Files.deleteIfExists(path);
        } catch (IOException cleanupError) {
            if (failure == null) throw cleanupError;
            failure.addSuppressed(cleanupError);
        }
    }

    @FunctionalInterface
    interface ContentWriter {
        void write(Path path) throws IOException;
    }
}
