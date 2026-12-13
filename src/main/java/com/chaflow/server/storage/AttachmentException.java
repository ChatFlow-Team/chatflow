package com.chaflow.server.storage;

import java.io.IOException;

/** An expected attachment failure whose message is safe to display to a client. */
public final class AttachmentException extends IOException {
    public AttachmentException(String message, Throwable cause) {
        super(message, cause);
    }
}
