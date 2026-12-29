package dev.florium.anticheat.api.config;

import java.net.URI;

/** Identical transport policy for the loader, web socket and HTTP client. No DNS lookups. */
public final class SaasEndpoint {
    private SaasEndpoint() {}

    public static URI parse(String value) {
        try {
            return require(URI.create(value.strip()));
        } catch (IllegalArgumentException | NullPointerException malformed) {
            // A malformed configuration may itself contain a secret. Never echo the input.
            throw invalid("https", "http");
        }
    }

    public static URI require(URI address) {
        return validate(address, "https", "http");
    }

    public static URI requireWebSocket(URI address) {
        return validate(address, "wss", "ws");
    }

    private static URI validate(URI address, String secure, String plain) {
        String host = address == null ? null : address.getHost();
        if (host == null || address.getRawUserInfo() != null || address.getRawQuery() != null
                || address.getRawFragment() != null || address.getPort() > 65535 || address.getPort() == 0) {
            throw invalid(secure, plain);
        }
        boolean local = "127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host) || "[::1]".equals(host);
        if (!secure.equalsIgnoreCase(address.getScheme()) && !(local && plain.equalsIgnoreCase(address.getScheme()))) {
            throw invalid(secure, plain);
        }
        return address;
    }

    private static IllegalArgumentException invalid(String secure, String plain) {
        return new IllegalArgumentException("Expected a valid " + secure + " address without credentials, query or fragment. "
                + "Local " + plain + " is restricted to localhost, 127.0.0.1 or [::1].");
    }
}
