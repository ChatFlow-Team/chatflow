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
        return host;
    }

    static int port() {
        return Integer.getInteger("chaflow.port", 5050);
    }
}
