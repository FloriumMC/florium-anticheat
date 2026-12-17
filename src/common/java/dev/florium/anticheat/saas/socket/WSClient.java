package dev.florium.anticheat.saas.socket;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.net.URI;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

public final class WSClient extends WebSocketClient {

    private final Consumer<WSClient> openHandler;
    private final Consumer<String> messageHandler;
    private final BiConsumer<WSClient, Exception> errorHandler;
    private final Consumer<WSClient> closeHandler;

    public WSClient(URI serverUri, String apiKey) {
        this(serverUri, apiKey, null, null, null);
    }

    public WSClient(
            URI serverUri,
            String apiKey,
            Consumer<String> messageHandler
    ) {
        this(serverUri, apiKey, null, messageHandler, null);
    }

    public WSClient(
            URI serverUri,
            String apiKey,
            Consumer<WSClient> openHandler,
            Consumer<String> messageHandler,
            Consumer<Exception> errorHandler
    ) {
        this(
                serverUri,
                apiKey,
                openHandler,
                messageHandler,
                errorHandler == null
                        ? null
                        : (client, exception) -> errorHandler.accept(exception),
                null);
    }

    public WSClient(
            URI serverUri,
            String apiKey,
            Consumer<WSClient> openHandler,
            Consumer<String> messageHandler,
            BiConsumer<WSClient, Exception> errorHandler,
            Consumer<WSClient> closeHandler
    ) {
        super(requireWebSocketUri(serverUri), new org.java_websocket.drafts.Draft_6455(),
                createHeaders(apiKey), 5000);
        this.openHandler = openHandler;
        this.messageHandler = messageHandler;
        this.errorHandler = errorHandler;
        this.closeHandler = closeHandler;
    }

    /** Release the reader, writer and heartbeat without waiting for the peer's close handshake. */
    public void shutdown() {
        setConnectionLostTimeout(0);
        closeConnection(1000, "Plugin disabled");
        java.net.Socket socket = getSocket();
        if (socket != null) {
            try {
                socket.close();
            } catch (java.io.IOException ignored) {
            }
        }
    }

    public boolean sendMessage(String message) {
        if (!isOpen()) {
            return false;
        }

        send(message);
        return true;
    }

    @Override
    public void onOpen(ServerHandshake handshake) {
        System.out.println("[websocket] connected");
        if (openHandler != null) {
            openHandler.accept(this);
        }
    }

    @Override
    public void onMessage(String message) {
        if (messageHandler != null) {
            messageHandler.accept(message);
        }
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
        System.out.println("[websocket] disconnected (code=" + code + ")");
        if (closeHandler != null) {
            closeHandler.accept(this);
        }
    }

    @Override
    public void onError(Exception exception) {
        if (errorHandler != null) {
            errorHandler.accept(this, exception);
        } else {
            System.err.println("[websocket] " + exception.getMessage());
        }
    }

    private static URI requireWebSocketUri(URI uri) {
        if (uri == null) {
            throw new IllegalArgumentException("Websocket URI must not be null");
        }

        String scheme = uri.getScheme();
        if (!"ws".equalsIgnoreCase(scheme) && !"wss".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("Websocket URI must use ws:// or wss://");
        }

        return uri;
    }

    private static Map<String, String> createHeaders(String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("API key must not be empty");
        }

        return Map.of("Authorization", "Bearer " + apiKey);
    }
}
