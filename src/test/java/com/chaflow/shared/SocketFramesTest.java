package com.chaflow.shared;

import java.io.BufferedReader;
import java.io.EOFException;
import java.io.StringReader;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SocketFramesTest {
    @Test void truncatedButOtherwiseValidFrameIsRejected() {
        BufferedReader reader = new BufferedReader(new StringReader("UPLOAD_ATTACHMENT\tvalid-base64"));
        assertThrows(EOFException.class, () -> SocketFrames.read(reader));
    }

    @Test void newlineDelimitedFramesAndNormalEndOfStreamAreSupported() throws Exception {
        BufferedReader reader = new BufferedReader(new StringReader("first\r\nsecond\n"));
        assertEquals("first", SocketFrames.read(reader));
        assertEquals("second", SocketFrames.read(reader));
        assertNull(SocketFrames.read(reader));
    }
}
