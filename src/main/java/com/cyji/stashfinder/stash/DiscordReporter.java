package com.cyji.stashfinder.stash;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

/**
 * Posts a stash report to a Discord webhook. Call from a background thread.
 *
 * Uses Discord's "components v2" layout, which is the only way to get picture, heading, coordinate
 * box and counts in that order in a single message. If Discord rejects it, the same content is sent
 * as two ordinary messages.
 */
public final class DiscordReporter {
    private static final String FILE_NAME = "stash.png";
    private static final int ACCENT = 0xF2B705;

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    public void send(String webhookUrl, StashData stash, byte[] png) throws IOException, InterruptedException {
        URI base = URI.create(webhookUrl.trim());
        if (base.getScheme() == null || base.getHost() == null) throw new IOException("the webhook URL is not a valid URL");

        String join = base.getRawQuery() == null ? "?" : "&";
        URI v2 = URI.create(base + join + "with_components=true&wait=true");
        int status = post(v2, componentsPayload(stash), png);
        if (status / 100 == 2) return;
        if (status != 400) throw new IOException("Discord answered HTTP " + status);

        URI classic = URI.create(base + join + "wait=true");
        status = post(classic, imagePayload(), png);
        if (status / 100 != 2) throw new IOException("Discord answered HTTP " + status);
        status = post(classic, textPayload(stash), null);
        if (status / 100 != 2) throw new IOException("Discord answered HTTP " + status);
    }

    static String coordinates(StashData s) {
        return "X: " + s.x() + "   Y: " + s.y() + "   Z: " + s.z() + "\n" + s.dimension();
    }

    static String counts(StashData s) {
        return "Double Chest: " + s.doubleChests()
            + "\nSingle Chest: " + s.singleChests()
            + "\nShulkers: " + s.shulkers()
            + "\nEnder chest: " + s.enderChests()
            + "\nSuspected owner: " + s.owner().replace("_", "\\_");
    }

    static JsonObject componentsPayload(StashData stash) {
        JsonObject media = new JsonObject();
        media.addProperty("url", "attachment://" + FILE_NAME);
        JsonObject item = new JsonObject();
        item.add("media", media);
        JsonObject gallery = component(12);
        gallery.add("items", array(item));

        JsonObject box = component(17);
        box.addProperty("accent_color", ACCENT);
        box.add("components", array(text(coordinates(stash))));

        JsonObject payload = base();
        payload.addProperty("flags", 1 << 15);
        payload.add("components", array(gallery, text("**Stash Found**"), box, text(counts(stash))));
        payload.add("attachments", array(attachment()));
        return payload;
    }

    static JsonObject imagePayload() {
        JsonObject payload = base();
        payload.add("attachments", array(attachment()));
        return payload;
    }

    static JsonObject textPayload(StashData stash) {
        JsonObject coords = new JsonObject();
        coords.addProperty("description", coordinates(stash));
        coords.addProperty("color", ACCENT);
        JsonObject counts = new JsonObject();
        counts.addProperty("description", counts(stash));

        JsonObject payload = base();
        payload.addProperty("content", "**Stash Found**");
        payload.add("embeds", array(coords, counts));
        return payload;
    }

    private static JsonObject base() {
        JsonObject payload = new JsonObject();
        // sign text must never be able to ping anyone
        JsonObject mentions = new JsonObject();
        mentions.add("parse", new JsonArray());
        payload.add("allowed_mentions", mentions);
        return payload;
    }

    private static JsonObject attachment() {
        JsonObject a = new JsonObject();
        a.addProperty("id", 0);
        a.addProperty("filename", FILE_NAME);
        return a;
    }

    private static JsonObject component(int type) {
        JsonObject c = new JsonObject();
        c.addProperty("type", type);
        return c;
    }

    private static JsonObject text(String content) {
        JsonObject c = component(10);
        c.addProperty("content", content);
        return c;
    }

    private static JsonArray array(JsonObject... objects) {
        JsonArray a = new JsonArray();
        for (JsonObject o : objects) a.add(o);
        return a;
    }

    /** Sends one message, waiting out rate limits. Returns the HTTP status. */
    private int post(URI uri, JsonObject payload, byte[] file) throws IOException, InterruptedException {
        String boundary = "csf-" + UUID.randomUUID();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        write(body, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"payload_json\"\r\n"
            + "Content-Type: application/json\r\n\r\n" + payload + "\r\n");
        if (file != null) {
            write(body, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"files[0]\"; filename=\""
                + FILE_NAME + "\"\r\nContent-Type: image/png\r\n\r\n");
            body.write(file);
            write(body, "\r\n");
        }
        write(body, "--" + boundary + "--\r\n");

        HttpRequest request = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "multipart/form-data; boundary=" + boundary)
            .header("User-Agent", "CyjiStashFinder")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
            .build();

        int status = 0;
        for (int attempt = 0; attempt < 4; attempt++) {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            status = response.statusCode();
            if (status != 429) break;
            double wait = response.headers().firstValue("Retry-After").map(Double::parseDouble).orElse(2.0);
            Thread.sleep((long) (Math.min(wait, 30) * 1000) + 250);
        }
        return status;
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }
}
