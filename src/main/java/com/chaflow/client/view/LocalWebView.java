package com.chaflow.client.view;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import javafx.concurrent.Worker;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import netscape.javascript.JSObject;

/** Loads a bundled page and exposes its actions only in that page's window. */
public final class LocalWebView {
    private static Path extractedWeb;

    private final WebView view = new WebView();
    private final WebEngine engine = view.getEngine();
    private final URI location;
    // WebKit holds Java bridge objects weakly.
    private final Object actions;
    private JSObject window;
    private boolean disposed;

    public LocalWebView(String resource, Object actions) {
        this.actions = actions;
        location = pageLocation(resource);
        view.setContextMenuEnabled(false);
        engine.setCreatePopupHandler(features -> null);
        engine.locationProperty().addListener((property, oldLocation, newLocation) -> {
            if (!isLocalPage(newLocation)) {
                detach();
                engine.getLoadWorker().cancel();
            }
        });
        engine.getLoadWorker().stateProperty().addListener((property, oldState, state) -> {
            if (state == Worker.State.SCHEDULED) {
                removeBridge();
            } else if (!disposed && state == Worker.State.SUCCEEDED && isLocalPage(engine.getLocation())) {
                window = (JSObject) engine.executeScript("window");
                window.setMember("chatflow", this.actions);
                window.call("chatflowReady");
            }
        });
        engine.load(location.toString());
    }

    /**
     * WebKit blocks CSS, scripts and images of a page with a CSP when it is
     * loaded from a jar (installed app), so those pages are copied to disk first.
     */
    private static URI pageLocation(String resource) {
        URL url = Objects.requireNonNull(LocalWebView.class.getResource("/web/" + resource));
        if (!"jar".equals(url.getProtocol())) {
            return URI.create(url.toExternalForm());
        }
        try {
            return extractWeb(url).resolve(resource).toUri();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static synchronized Path extractWeb(URL page) throws IOException {
        if (extractedWeb != null) {
            return extractedWeb;
        }
        Path directory = Files.createTempDirectory("chatflow-web-");
        directory.toFile().deleteOnExit();
        JarURLConnection connection = (JarURLConnection) page.openConnection();
        connection.setUseCaches(false);
        try (JarFile jar = connection.getJarFile()) {
            for (JarEntry entry : jar.stream().toList()) {
                String name = entry.getName();
                if (entry.isDirectory() || !name.startsWith("web/")) {
                    continue;
                }
                Path target = directory.resolve(name.substring("web/".length())).normalize();
                if (!target.startsWith(directory)) {
                    throw new IOException("Invalid resource path: " + name);
                }
                Files.createDirectories(target.getParent());
                try (InputStream input = jar.getInputStream(entry)) {
                    Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
                }
                target.toFile().deleteOnExit();
            }
        }
        extractedWeb = directory;
        return directory;
    }

    public WebView root() {
        return view;
    }

    public void call(String function, Object... arguments) {
        if (window != null && isLocalPage(engine.getLocation())) {
            window.call(function, arguments);
        }
    }

    private boolean isLocalPage(String url) {
        try {
            return url != null && location.equals(URI.create(url));
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public void detach() {
        disposed = true;
        removeBridge();
    }

    private void removeBridge() {
        if (window != null) {
            window.removeMember("chatflow");
            window = null;
        }
    }
}