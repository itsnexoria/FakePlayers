package xyz.nexoria.fakeplayers;

import com.google.gson.*;
import com.google.gson.reflect.TypeToken;
import com.velocitypowered.api.util.GameProfile;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

/** Resolves real skins from Mojang for fake names and caches them in skins.json (rate limited). */
public class Skins {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final Path file;
    private final Map<String, String[]> cache = new ConcurrentHashMap<>();
    private final ExecutorService ex = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "FakePlayers-Skins"); t.setDaemon(true); return t;
    });

    public Skins(Path dir) {
        file = dir.resolve("skins.json");
        try {
            if (Files.exists(file)) {
                Map<String, String[]> m = gson.fromJson(Files.readString(file), new TypeToken<Map<String, String[]>>() { }.getType());
                if (m != null) cache.putAll(m);
            }
        } catch (Exception ignored) { }
    }

    public CompletableFuture<List<GameProfile.Property>> get(String name) {
        if (name == null || !name.matches("[A-Za-z0-9_]{1,16}")) return CompletableFuture.completedFuture(List.of());
        String key = name.toLowerCase();
        String[] c = cache.get(key);
        if (c != null) return CompletableFuture.completedFuture(toProps(c));
        return CompletableFuture.supplyAsync(() -> fetch(key, name), ex);
    }

    private List<GameProfile.Property> fetch(String key, String name) {
        try {
            HttpResponse<String> r1 = http.send(HttpRequest.newBuilder(URI.create("https://api.mojang.com/users/profiles/minecraft/" + name))
                    .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r1.statusCode() == 404 || r1.statusCode() == 204) { store(key, new String[0]); return List.of(); }
            if (r1.statusCode() != 200) return List.of();
            String id = JsonParser.parseString(r1.body()).getAsJsonObject().get("id").getAsString();
            Thread.sleep(600);
            HttpResponse<String> r2 = http.send(HttpRequest.newBuilder(URI.create("https://sessionserver.mojang.com/session/minecraft/profile/" + id + "?unsigned=false"))
                    .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r2.statusCode() != 200) return List.of();
            for (JsonElement el : JsonParser.parseString(r2.body()).getAsJsonObject().getAsJsonArray("properties")) {
                JsonObject o = el.getAsJsonObject();
                if ("textures".equals(o.get("name").getAsString()) && o.has("signature")) {
                    String[] v = {o.get("value").getAsString(), o.get("signature").getAsString()};
                    store(key, v);
                    Thread.sleep(600);
                    return toProps(v);
                }
            }
            store(key, new String[0]);
        } catch (Exception ignored) { }
        return List.of();
    }

    private void store(String key, String[] v) {
        cache.put(key, v);
        try {
            Path tmp = file.resolveSibling("skins.json.tmp");
            Files.writeString(tmp, gson.toJson(cache));
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) { }
    }

    private static List<GameProfile.Property> toProps(String[] c) {
        return c.length == 2 ? List.of(new GameProfile.Property("textures", c[0], c[1])) : List.of();
    }
}
