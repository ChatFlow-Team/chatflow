package com.chaflow.client;

import com.chaflow.client.controller.AuthController;
import com.chaflow.client.controller.ChatController;
import com.chaflow.client.controller.MessengerController;
import com.chaflow.client.service.AuthService;
import com.chaflow.client.service.ChatService;
import com.chaflow.client.service.SocketService;
import com.chaflow.client.view.LocalWebView;
import com.chaflow.client.view.MessengerView;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Stage;

public class ChaFlowApp extends Application {
    private String serverHost;
    private int serverPort;
    private SocketService socket;
    private AuthController authController;
    private MessengerController messengerController;
    private ChatController chatController;
    private ExecutorService io;
    private Stage stage;
    private volatile SocketClient.AuthResult account;
    private volatile boolean stopped;
    private boolean signingOut;
    private LocalWebView authPage;
    private MessengerView messengerView;

    private void newConnection() {
        socket = new SocketService(new SocketClient(serverHost, serverPort));
        authController = new AuthController(new AuthService(socket));
        messengerController = new MessengerController(new ChatService(socket));
        chatController = new ChatController(new ChatService(socket));
        io = Executors.newSingleThreadExecutor(action -> {
            Thread thread = new Thread(action, "chatflow-network");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public void start(Stage stage) {
        this.stage = stage;
        serverHost = ClientConfig.host();
        serverPort = ClientConfig.port();
        newConnection();
        showAuth("");
        stage.show();
    }

    private void showAuth(String notice) {
        showAuthPage("Connexion", new LocalWebView("login.html", new LoginActions(notice)));
    }

    private void showAuthPage(String title, LocalWebView page) {
        if (authPage != null) authPage.detach();
        authPage = page;
        stage.setTitle("ChatFlow — " + title);
        replaceContent(page.root());
        page.root().requestFocus();
    }

    /** Keep one Scene so window geometry and the native window mode survive navigation. */
    private void replaceContent(javafx.scene.Parent root) {
        if (stage.getScene() == null) {
            var screen = javafx.stage.Screen.getPrimary().getVisualBounds();
            stage.setScene(new Scene(root,
                    Math.min(1100, screen.getWidth() * 0.85),
                    Math.min(720, screen.getHeight() * 0.85)));
            stage.setMinWidth(420);
            stage.setMinHeight(520);
        }
        else stage.getScene().setRoot(root);
    }

    private void authenticate(Supplier<SocketClient.AuthResult> request, boolean registration) {
        LocalWebView page = authPage;
        MessengerController messenger = messengerController;
        io.submit(() -> {
            SocketClient.AuthResult result = request.get();
            if (result.successful()) account = result;
            if (stopped) return;
            Platform.runLater(() -> {
                if (stopped || authPage != page) return;
                if (!result.successful()) {
                    page.call(registration ? "registrationFailed" : "authFailed", authError(result.message()));
                } else if (registration) {
                    showMessenger();
                } else {
                    page.call("authSucceeded", result.displayName());
                    page.call("updateConversationSummary", -1);
                    io.submit(() -> {
                        try {
                            int count = messenger.conversations(result.token()).size();
                            Platform.runLater(() -> {
                                if (!stopped && authPage == page) page.call("updateConversationSummary", count);
                            });
                        } catch (IOException error) {
                            Platform.runLater(() -> {
                                if (!stopped && authPage == page) page.call("welcomeFailed", SocketClient.message(error));
                            });
                        }
                    });
                }
            });
        });
    }

    public final class LoginActions {
        private final String notice;

        private LoginActions(String notice) {
            this.notice = notice;
        }

        public void ready() {
            if (!notice.isEmpty()) authPage.call("showError", notice);
        }

        public void login(String phone, String password) {
            AuthController auth = authController;
            authenticate(() -> auth.login(phone, password), false);
        }

        public void openRegistration() {
            if (account == null) showRegistration();
        }

        public void openMessenger() {
            if (account != null) showMessenger();
        }
    }

    private static String authError(String message) {
        return switch (message) {
            case "Incorrect phone number or password." -> "Numéro de téléphone ou mot de passe incorrect.";
            case "Phone number or username is already registered." -> "Ce numéro de téléphone ou ce pseudo est déjà utilisé.";
            default -> message;
        };
    }

    private void showRegistration() {
        showAuthPage("Inscription", new LocalWebView("register.html", new RegistrationActions()));
    }

    public final class RegistrationActions {
        public void register(String phone, String username, String displayName, String password) {
            AuthController auth = authController;
            authenticate(() -> auth.register(phone, username, displayName, password), true);
        }

        public void openLogin() {
            showAuth("");
        }
    }

    private void showMessenger() {
        authPage.detach();
        authPage = null;
        messengerView = new MessengerView(account, messengerController, chatController, io, this::signOut);
        stage.setTitle("ChatFlow — Messagerie");
        replaceContent(messengerView.root());
    }

    private void signOut() {
        if (signingOut) return;
        signingOut = true;
        cleanup(true);
    }

    /** Cancels local work immediately, then closes sockets and logs out off the FX thread. */
    private void cleanup(boolean returnToLogin) {
        if (authPage != null) authPage.detach();
        authPage = null;
        Runnable closeEvents = messengerView == null ? () -> {} : messengerView.detach();
        SocketService connection = socket;
        ExecutorService pending = io;
        pending.shutdownNow();
        Thread cleanup = new Thread(() -> {
            closeEvents.run();
            connection.close();
            try {
                pending.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
            SocketClient.AuthResult previous = account;
            String failure = previous == null ? "" : releaseSession(previous);
            if (!returnToLogin) {
                if (!failure.isEmpty()) System.err.println(failure);
                return;
            }
            Platform.runLater(() -> {
                if (stopped) return;
                account = null;
                messengerView = null;
                signingOut = false;
                newConnection();
                showAuth(failure);
            });
        }, "chatflow-disconnect");
        // A non-daemon thread lets bounded server logout finish after the last window closes.
        cleanup.setDaemon(false);
        cleanup.start();
    }

    private String releaseSession(SocketClient.AuthResult previous) {
        try (SocketService logout = new SocketService(new SocketClient(serverHost, serverPort))) {
            logout.logout(previous.token());
            return "";
        } catch (IOException error) {
            return "Connexion locale fermée. La déconnexion du serveur n’a pas pu être confirmée : "
                    + SocketClient.message(error);
        }
    }

    @Override
    public void stop() {
        if (stopped) return;
        stopped = true;
        if (!signingOut) cleanup(false);
    }

    public static void main(String[] args) { launch(args); }
}
