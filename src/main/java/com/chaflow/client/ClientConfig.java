package com.chaflow.client;

import io.github.cdimascio.dotenv.Dotenv;

final class ClientConfig {
    private static final Dotenv DOTENV = Dotenv.configure().ignoreIfMissing().load();

    private ClientConfig() {
    }

    static String host() {
        String host = System.getProperty("chaflow.host");
        if (host == null || host.isBlank()) {
            host = System.getenv("CHAFLOW_HOST");
        }
        if (host == null || host.isBlank()) {
            host = DOTENV.get("CHAFLOW_HOST", "127.0.0.1");
        }
        host = host.trim();
        if (host.isEmpty()) {
            throw new IllegalArgumentException("CHAFLOW_HOST must not be empty.");
        }
        return host;
    }

    static int port() {
        String configured = System.getProperty("chaflow.port");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("CHAFLOW_PORT");
        }
        if (configured == null || configured.isBlank()) {
            configured = DOTENV.get("CHAFLOW_PORT", "5050");
        }
        try {
            int port = Integer.parseInt(configured.trim());
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("CHAFLOW_PORT must be between 1 and 65535.");
            }
            return port;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Invalid CHAFLOW_PORT: " + configured, exception);
        }
    }
}
