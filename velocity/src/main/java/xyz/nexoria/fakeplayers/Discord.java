package xyz.nexoria.fakeplayers;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.google.inject.Inject;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.player.TabListEntry;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.util.GameProfile;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.permission.Tristate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.slf4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

class Discord extends Module {
    Discord(FakePlayers core) { super(core); }


    // ---------------------------------------------------------------- Discord voice-channel status (REST)

    final java.net.http.HttpClient discordHttp = java.net.http.HttpClient.newHttpClient();
    final Map<String, Long> discordLast = new ConcurrentHashMap<>();
    final Map<String, String> discordName = new ConcurrentHashMap<>();
    final Set<String> discordWarned = ConcurrentHashMap.newKeySet();
    volatile long discordBackoffUntil;

    void updateDiscord() {
        try {
            Config.Discord d = core.cfg.discord;
            if (!d.enabled || d.botToken == null || d.botToken.isBlank()) return;
            long now = System.currentTimeMillis();
            if (now < discordBackoffUntil) return;
            for (Config.DiscordChannel c : d.channels) {
                if (c.channelId == null || !c.channelId.matches("\\d{5,25}")) {
                    if (c.channelId != null && !c.channelId.isBlank() && discordWarned.add("bad:" + c.server))
                        core.logger.warn("FakePlayers: discord channelId for '{}' is not a number", c.server);
                    continue;
                }
                int online = "*".equals(c.server) ? core.proxy.getPlayerCount() + core.fakes.size() : core.tabPlaceholders.activityOf(c.server.toLowerCase());
                String name = c.format.replace("{online}", String.valueOf(online)).replace("{max}", String.valueOf(c.max));
                if (name.length() > 100) name = name.substring(0, 100);
                if (name.equals(discordName.get(c.channelId))) continue;
                if (now - discordLast.getOrDefault(c.channelId, 0L) < d.minIntervalSeconds * 1000L) continue;
                discordLast.put(c.channelId, now);
                patchDiscord(c, name, d.botToken);
            }
        } catch (Throwable t) {
            core.dbg("discord update failed: %s", t.toString());
        }
    }

    void patchDiscord(Config.DiscordChannel c, String name, String token) {
        JsonObject body = new JsonObject();
        body.addProperty("name", name);
        java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(java.net.URI.create("https://discord.com/api/v10/channels/" + c.channelId))
                .timeout(java.time.Duration.ofSeconds(10))
                .header("Authorization", "Bot " + token)
                .header("Content-Type", "application/json")
                .header("User-Agent", "DiscordBot (FakePlayers, 3.0)")
                .method("PATCH", java.net.http.HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        discordHttp.sendAsync(req, java.net.http.HttpResponse.BodyHandlers.ofString()).thenAccept(resp -> {
            int code = resp.statusCode();
            if (code == 200) {
                discordName.put(c.channelId, name);
                core.dbg("discord: %s -> %s", c.server, name);
            } else if (code == 429) {
                double retry = 60;
                try { retry = JsonParser.parseString(resp.body()).getAsJsonObject().get("retry_after").getAsDouble(); } catch (Exception ignored) { }
                discordBackoffUntil = System.currentTimeMillis() + (long) (retry * 1000) + 2000;
                discordLast.remove(c.channelId);
                core.dbg("discord: rate limited, waiting %.0fs", retry);
            } else {
                if (discordWarned.add(c.channelId + ":" + code))
                    core.logger.warn("FakePlayers: Discord answered {} for channel {} ({}): {}", code, c.channelId, c.server,
                            resp.body().length() > 200 ? resp.body().substring(0, 200) : resp.body());
            }
        }).exceptionally(t -> {
            core.dbg("discord request failed: %s", t.toString());
            discordLast.remove(c.channelId);
            return null;
        });
    }}
