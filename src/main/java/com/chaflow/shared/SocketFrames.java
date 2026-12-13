package com.chaflow.shared;

import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;

/** The existing text protocol requires a newline even when the peer closes its output. */
public final class SocketFrames {
    private SocketFrames() { }

    public static String read(BufferedReader reader) throws IOException {
        StringBuilder frame = new StringBuilder();
        int character;
        while ((character = reader.read()) != -1) {
            if (character == '\n') {
                if (!frame.isEmpty() && frame.charAt(frame.length() - 1) == '\r') {
                    frame.setLength(frame.length() - 1);
                }
                return frame.toString();
            }
            frame.append((char) character);
        }
        if (!frame.isEmpty()) throw new EOFException("Transfert interrompu : données incomplètes.");
        return null;
    }
}
