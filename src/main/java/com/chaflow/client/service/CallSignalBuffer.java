package com.chaflow.client.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** FX-thread-confined inbox for events overtaking a CALL_START/CALL_ACCEPT response. */
public final class CallSignalBuffer {
    private static final int LIMIT = 256;
    private final Map<Long, List<String>> signals = new LinkedHashMap<>();
    private final Set<Long> accepted = new HashSet<>();
    private long expectedId = -1;
    private boolean awaitingStart;
    private int size;

    public void beginOutgoing() {
        clear();
        awaitingStart = true;
    }

    public void expectIncoming(long id) {
        clear();
        expectedId = id;
    }

    public void acceptedBeforeStart(long id) {
        if (awaitingStart && id > 0 && accepted.size() < LIMIT) accepted.add(id);
    }

    /** Bind the server response, discarding events belonging to any other call. */
    public boolean activate(long id) {
        boolean wasAccepted = accepted.contains(id);
        expectedId = id;
        awaitingStart = false;
        accepted.clear();
        signals.keySet().removeIf(key -> key != id);
        size = signals.getOrDefault(id, List.of()).size();
        return wasAccepted;
    }

    public boolean offer(long id, String payload) {
        if (id <= 0 || payload == null || payload.isBlank()
                || (!awaitingStart && id != expectedId) || size >= LIMIT) return false;
        signals.computeIfAbsent(id, ignored -> new ArrayList<>()).add(payload);
        size++;
        return true;
    }

    public List<String> drain(long id) {
        if (id != expectedId) return List.of();
        List<String> pending = signals.remove(id);
        if (pending == null) return List.of();
        size -= pending.size();
        return List.copyOf(pending);
    }

    public void clear() {
        signals.clear();
        accepted.clear();
        expectedId = -1;
        awaitingStart = false;
        size = 0;
    }
}
