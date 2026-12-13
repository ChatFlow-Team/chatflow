package com.chaflow.shared;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class AttachmentFilesTest {
    @TempDir Path directory;

    @Test void successfulSaveAndReplacementKeepOnlyTheCompleteDestination() throws Exception {
        Path target = directory.resolve("download.txt");
        AttachmentFiles.save(target, new byte[]{1, 2}, false);
        assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(target));
        AttachmentFiles.save(target, new byte[]{3, 4}, true);
        assertArrayEquals(new byte[]{3, 4}, Files.readAllBytes(target));
        assertOnly(target);
    }

    @Test void failedPartialWritePreservesExistingFileAndRemovesTemporary() throws Exception {
        Path target = Files.writeString(directory.resolve("existing.txt"), "original");
        IOException failure = new IOException("simulated disk full");
        assertSame(failure, assertThrows(IOException.class, () -> AttachmentFiles.save(target, true, temporary -> {
            Files.writeString(temporary, "partial");
            throw failure;
        })));
        assertEquals("original", Files.readString(target));
        assertOnly(target);
    }

    @Test void failedPartialWriteDoesNotPublishANewDestination() throws Exception {
        Path target = directory.resolve("download.txt");
        assertThrows(IOException.class, () -> AttachmentFiles.save(target, false, temporary -> {
            Files.writeString(temporary, "partial");
            throw new IOException("simulated disk error");
        }));
        try (var files = Files.list(directory)) { assertEquals(0, files.count()); }
    }

    @Test void concurrentDestinationIsNotReplacedWithoutConsent() throws Exception {
        Path target = directory.resolve("download.txt");
        assertThrows(FileAlreadyExistsException.class, () -> AttachmentFiles.save(target, false, temporary -> {
            Files.writeString(temporary, "new bytes");
            Files.writeString(target, "concurrent file");
        }));
        assertEquals("concurrent file", Files.readString(target));
        assertOnly(target);
    }

    @Test void cancelledWriteCleansTemporaryAndPreservesDestination() throws Exception {
        Path target = Files.writeString(directory.resolve("download.txt"), "original");
        try {
            assertThrows(InterruptedIOException.class, () -> AttachmentFiles.save(target, true, temporary -> {
                Files.writeString(temporary, "partial");
                Thread.currentThread().interrupt();
            }));
        } finally { Thread.interrupted(); }
        assertEquals("original", Files.readString(target));
        assertOnly(target);
    }

    @Test void failedCleanupPreservesTheOriginalFailure() throws Exception {
        Path target = directory.resolve("download.txt");
        IOException failure = new IOException("original disk failure");
        assertSame(failure, assertThrows(IOException.class, () -> AttachmentFiles.save(target, false, temporary -> {
            Files.delete(temporary);
            Files.createDirectory(temporary);
            Files.writeString(temporary.resolve("busy"), "cannot delete this nonempty directory");
            throw failure;
        })));
        assertEquals(1, failure.getSuppressed().length);
        assertInstanceOf(DirectoryNotEmptyException.class, failure.getSuppressed()[0]);
        assertFalse(Files.exists(target));
    }

    @Test void missingDestinationDirectoryIsReportedWithoutAFile() {
        Path target = directory.resolve("missing/download.txt");
        assertThrows(NoSuchFileException.class, () -> AttachmentFiles.save(target, new byte[]{1}, false));
        assertFalse(Files.exists(target));
    }

    @Test void failedPublicationPreservesAnExistingDirectoryAndCleansTemporary() throws Exception {
        Path target = Files.createDirectory(directory.resolve("existing"));
        Path child = Files.writeString(target.resolve("preserve.txt"), "original");
        assertThrows(IOException.class, () -> AttachmentFiles.save(target, new byte[]{1}, true));
        assertEquals("original", Files.readString(child));
        assertOnly(target);
    }

    @Test void deniedDirectoryLeavesTheExistingFileUntouched() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"));
        Path target = Files.writeString(directory.resolve("existing.txt"), "original");
        var permissions = Files.getPosixFilePermissions(directory);
        try {
            Files.setPosixFilePermissions(directory, java.util.Set.of(
                    java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                    java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE));
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isWritable(directory));
            assertThrows(AccessDeniedException.class, () -> AttachmentFiles.save(target, new byte[]{1}, true));
            assertEquals("original", Files.readString(target));
        } finally { Files.setPosixFilePermissions(directory, permissions); }
        assertOnly(target);
    }

    private void assertOnly(Path target) throws IOException {
        try (var files = Files.list(directory)) { assertEquals(java.util.List.of(target), files.toList()); }
    }
}
