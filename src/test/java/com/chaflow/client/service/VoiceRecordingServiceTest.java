package com.chaflow.client.service;

import java.lang.reflect.Proxy;
import java.io.ByteArrayInputStream;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sound.sampled.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class VoiceRecordingServiceTest {
    public static TargetDataLine microphone(CountDownLatch read, AtomicBoolean closed) {
        return microphone(read, closed, 1);
    }
    public static TargetDataLine microphone(CountDownLatch read, AtomicBoolean closed, int chunks) {
        var remaining = new java.util.concurrent.atomic.AtomicInteger(chunks);
        return (TargetDataLine) Proxy.newProxyInstance(TargetDataLine.class.getClassLoader(), new Class[]{TargetDataLine.class}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "read":
                    if (remaining.getAndDecrement() > 0) { read.countDown(); return 3200; }
                    while (!closed.get()) Thread.sleep(5);
                    return 0;
                case "close": closed.set(true); return null;
                case "isOpen": return !closed.get();
                case "getFormat": return VoiceRecordingService.FORMAT;
                default: return null;
            }
        });
    }
    @Test void stopCreatesCompatibleWavOffCallerThreadAndReleasesMicrophone() throws Exception {
        CountDownLatch read = new CountDownLatch(1); AtomicBoolean closed = new AtomicBoolean();
        try (VoiceRecordingService service = new VoiceRecordingService(() -> microphone(read, closed))) {
            var future = service.start(() -> assertEquals("chatflow-voice-capture", Thread.currentThread().getName()));
            assertTrue(read.await(3, TimeUnit.SECONDS));
            service.stop(); var clip = future.get(3, TimeUnit.SECONDS);
            service.released().get(3, TimeUnit.SECONDS);
            assertTrue(closed.get()); assertEquals(.1, clip.seconds(), .001);
            try (var audio = AudioSystem.getAudioInputStream(new ByteArrayInputStream(clip.wav()))) {
                assertEquals(16000, audio.getFormat().getSampleRate()); assertEquals(1600, audio.getFrameLength());
            }
        }
    }
    @Test void cancellationDiscardsResultAndClosesLine() throws Exception {
        CountDownLatch read = new CountDownLatch(1); AtomicBoolean closed = new AtomicBoolean();
        try (VoiceRecordingService service = new VoiceRecordingService(() -> microphone(read, closed))) {
            var future = service.start(() -> {}); assertTrue(read.await(3, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, () -> service.start(() -> {}));
            service.cancel(); service.released().get(3, TimeUnit.SECONDS);
            assertTrue(future.isCancelled()); assertTrue(closed.get());
        }
    }
    @Test void failureIsReportedAndClosedServiceCannotCapture() throws Exception {
        VoiceRecordingService service = new VoiceRecordingService(() -> { throw new IllegalStateException("unavailable"); });
        assertThrows(ExecutionException.class, () -> service.start(() -> {}).get(3, TimeUnit.SECONDS));
        service.close(); assertThrows(IllegalStateException.class, () -> service.start(() -> {}));
    }
}
