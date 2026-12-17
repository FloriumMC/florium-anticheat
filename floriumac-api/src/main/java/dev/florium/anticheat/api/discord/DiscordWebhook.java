package dev.florium.anticheat.api.discord;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

public class DiscordWebhook {

    private static volatile HttpClient http;
    private static volatile boolean stopped;

    public static synchronized void start() {
        stopped = false;
    }

    private static synchronized HttpClient client() {
        if (stopped) throw new IllegalStateException("Discord client is stopped");
        if (http == null) {
            http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        }
        return http;
    }

    public static synchronized void shutdown() {
        stopped = true;
        HttpClient previous = http;
        http = null;
        if (previous != null) previous.shutdownNow();
    }

    public static String BASE;
    public static void send(String message) {
        send(BASE, message);
    }
    public static void send(String webhookUrl, String message) {
        try {
            String json = "{\"content\":\"" + escapeJson(message) + "\"}";

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(webhookUrl))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();

            HttpResponse<String> response = client().send(
                    request,
                    HttpResponse.BodyHandlers.ofString()
            );

            System.out.println("Discord response: " + response.statusCode());
            System.out.println(response.body());

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static String escapeJson(String text) {
        return text
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }

    public static void main(String[] args) {
        send(
                BASE,
                "Hello from Java!"
        );
    }
    public static void sendDetection(
            String webhookUrl,
            String player,
            String check,
            String message,
            float vl,
            int ping
    ) {
        String headUrl = "https://minotar.net/avatar/"
                + player
                + "/128.png";

        String json = """
            {
              "embeds": [
                {
                  "title": "Florium AntiCheat",
                  "color": 16711680,
                  "thumbnail": {
                    "url": "%s"
                  },
                  "fields": [
                    {
                      "name": "Player",
                      "value": "%s",
                      "inline": true
                    },
                    {
                      "name": "Check",
                      "value": "%s (%s)",
                      "inline": true
                    },
                    {
                      "name": "VL",
                      "value": "%f",
                      "inline": true
                    },
                    {
                      "name": "Ping",
                      "value": "%dms",
                      "inline": true
                    }
                  ]
                }
              ]
            }
            """.formatted(
                escapeJson(headUrl),
                escapeJson(player),
                escapeJson(check),
                escapeJson(message),
                vl,
                ping
        );

        sendJson(webhookUrl, json);
    }
    public static void sendEmbed(
            String webhookUrl,
            String title,
            String description,
            int color
    ) {
        String json = """
                {
                  "embeds": [
                    {
                      "title": "%s",
                      "description": "%s",
                      "color": %d
                    }
                  ]
                }
                """.formatted(
                escapeJson(title),
                escapeJson(description),
                color
        );

        sendJson(webhookUrl, json);
    }

    private static void sendJson(String webhookUrl, String json) {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(webhookUrl))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();

        if (stopped) return;
        client().sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenAccept(response -> {
                    if (response.statusCode() != 204) {
                        System.err.println(
                                "Discord webhook error: "
                                        + response.statusCode()
                                        + " -> "
                                        + response.body()
                        );
                    }
                })
                .exceptionally(e -> {
                    e.printStackTrace();
                    return null;
                });
    }
}
