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

class Editor extends Module {
    Editor(FakePlayers core) { super(core); }


    // ---------------------------------------------------------------- per-fake overrides (/fp edit)

    final Map<String, Map<String, String>> overrides = new ConcurrentHashMap<>();
    static final List<String> EDIT_FIELDS = List.of("rank", "skin", "flag", "suffix", "personality", "server", "reset");

    /** Menu action -> fakeplayers.menu.<action>; fakeplayers.admin allows everything. Off unless perms.enforceMenu. */
    boolean allowed(Player p, String action) {
        if (!core.cfg.perms.enforceMenu) return true;
        return p.hasPermission("fakeplayers.admin") || p.hasPermission("fakeplayers.menu." + action);
    }
    String ov(String name, String key) {
        Map<String, String> o = overrides.get(name.toLowerCase());
        return o == null ? null : o.get(key);
    }

    synchronized void saveOverrides() {
        try {
            Path tmp = core.dir.resolve("overrides.json.tmp");
            Files.writeString(tmp, core.gson.toJson(overrides));
            Files.move(tmp, core.dir.resolve("overrides.json"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            core.logger.warn("could not save overrides.json: {}", e.toString());
        }
    }

    void applyOverrides(Fake f) {
        String r = ov(f.name, "rank");
        if (r != null) {
            Config.Rank rk = core.population.rankFor(r);
            f.prefix = rk.prefix; f.sortKey = rk.sortKey; f.suffix = rk.suffix == null ? "" : rk.suffix; f.rankName = rk.name;
        }
        String s = ov(f.name, "suffix");
        if (s != null) f.suffix = s;
        String fl = ov(f.name, "flag");
        if (fl != null) f.flag = fl;
        String pe = ov(f.name, "personality");
        if (pe != null) f.personality = core.population.pickPersonality(pe);
    }

    void editFake(CommandSource src, String[] a) {
        if (a.length < 3 || !EDIT_FIELDS.contains(a[2].toLowerCase())) {
            src.sendMessage(Component.text("/fp edit <name> <" + String.join("|", EDIT_FIELDS) + "> [value]   (no value = clear that override)"));
            return;
        }
        String value = a.length > 3 ? String.join(" ", Arrays.copyOfRange(a, 3, a.length)) : "";
        src.sendMessage(Component.text(doEdit(a[1], a[2].toLowerCase(), value)));
    }

    /** Shared by /fp edit and the in-game menu. */
    String doEdit(String name, String field, String value) {
        if (!EDIT_FIELDS.contains(field)) return "Unknown field " + field;
        String key = name.toLowerCase();
        if (field.equals("reset")) {
            overrides.remove(key);
        } else {
            Map<String, String> o = overrides.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
            if (value.isEmpty()) o.remove(field); else o.put(field, value);
            if (o.isEmpty()) overrides.remove(key);
        }
        saveOverrides();
        Fake f = core.fakes.stream().filter(x -> x.name.equalsIgnoreCase(name)).findFirst().orElse(null);
        if (f == null) return "Saved for " + name + " (applies the next time this fake joins).";
        applyLive(f, field);
        return "Updated " + f.name + ": " + field + (value.isEmpty() ? " cleared" : " = " + value);
    }

    /** Network-wide buttons of /fpmenu. */
    void control(Player p, String key, String value) {
        Config c = core.cfg;
        String msg;
        switch (key) {
            case "pause" -> { core.paused = !core.paused; msg = core.paused ? "Paused." : "Resumed."; }
            case "chat" -> msg = save("chat", "enabled", c.chat.enabled = !c.chat.enabled);
            case "welcome" -> msg = save("chat", "welcomeNew", c.chat.welcomeNew = !c.chat.welcomeNew);
            case "ai" -> msg = save("ai", "enabled", c.ai.enabled = !c.ai.enabled);
            case "afk" -> msg = save("afk", "enabled", c.afk.enabled = !c.afk.enabled);
            case "msg" -> msg = save("msg", "enabled", c.msg.enabled = !c.msg.enabled);
            case "votes" -> msg = save("votes", "enabled", c.votes.enabled = !c.votes.enabled);
            case "events" -> msg = save("events", "enabled", c.events.enabled = !c.events.enabled);
            case "director" -> msg = save("ai", "director", c.ai.director = !c.ai.director);
            case "ping" -> msg = save(null, "updatePingCount", c.updatePingCount = !c.updatePingCount);
            case "min", "max" -> {
                int step;
                try { step = Integer.parseInt(value); } catch (NumberFormatException e) { return; }
                if (key.equals("min")) msg = save(null, "min", c.min = Math.max(0, Math.min(c.max, c.min + step)));
                else msg = save(null, "max", c.max = Math.max(c.min, c.max + step));
            }
            case "clear" -> {
                for (Fake f : new ArrayList<>(core.fakes)) core.population.removeFake(f);
                msg = "All fakes removed.";
            }
            case "reload" -> {
                core.storage.load();
                msg = "Reloaded, " + core.storage.warnings.size() + " warning(s)." + (core.storage.warnings.isEmpty() ? "" : " " + String.join("; ", core.storage.warnings));
            }
            case "status" -> { core.commands.new Cmd().status(p); return; }
            case "maintenance" -> {
                String sn = value.toLowerCase();
                if (core.population.maintenance.contains(sn)) { core.population.maintenance.remove(sn); msg = "Maintenance off for " + value; core.population.saveMaintenance(); }
                else {
                    core.population.maintenance.add(sn);
                    for (Fake f : new ArrayList<>(core.fakes)) if (f.server.equalsIgnoreCase(sn)) core.population.removeFake(f);
                    msg = "Maintenance on for " + value; core.population.saveMaintenance();
                }
            }
            case "restart" -> {
                if (core.proxy.getServer(value).isEmpty()) return;
                core.population.restartWave(core.proxy.getServer(value).get().getServerInfo().getName());
                msg = "Simulating a restart of " + value;
            }
            default -> { return; }
        }
        p.sendMessage(Component.text(msg, NamedTextColor.GREEN));
        core.messaging.broadcastState();
    }

    /** Changes one setting in config.json, leaving any other hand edits alone. */
    private String save(String section, String key, Object value) {
        String label = (section == null ? "" : section + ".") + key + " = " + value;
        try {
            Path file = core.dir.resolve("config.json");
            JsonObject root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            JsonObject at = root;
            if (section != null) {
                if (!root.has(section)) root.add(section, new JsonObject());
                at = root.getAsJsonObject(section);
            }
            at.add(key, core.gson.toJsonTree(value));
            Files.writeString(file, core.gson.toJson(root));
            return label;
        } catch (Exception e) {
            core.logger.warn("could not save {}: {}", label, e.toString());
            return label + " (not saved, see console)";
        }
    }

    String menuState() {
        Config c = core.cfg;
        return "pause:" + (core.paused ? 1 : 0) + "|chat:" + bit(c.chat.enabled) + "|welcome:" + bit(c.chat.welcomeNew) + "|ai:" + bit(c.ai.enabled)
                + "|afk:" + bit(c.afk.enabled) + "|msg:" + bit(c.msg.enabled) + "|votes:" + bit(c.votes.enabled) + "|events:" + bit(c.events.enabled)
                + "|director:" + bit(c.ai.director) + "|ping:" + bit(c.updatePingCount) + "|min:" + c.min + "|max:" + c.max;
    }

    private static int bit(boolean b) { return b ? 1 : 0; }

    void menuEdit(String name, String field, String value) {
        Fake f = core.fakes.stream().filter(x -> x.name.equalsIgnoreCase(name)).findFirst().orElse(null);
        switch (field) {
            case "remove" -> { if (f != null) core.population.removeFake(f); }
            case "say" -> { if (f != null && !value.isBlank()) core.messaging.sendTo(f.server, "CHAT", f.prefix, f.name, value); }
            case "add" -> core.population.addFake(name, false);
            case "away" -> {
                if (f == null) return;
                boolean away = !f.afk();
                f.afkUntil = away ? System.currentTimeMillis() + Math.max(1, core.range(core.cfg.afk.durationSeconds)) * 1000L : 0;
                core.messaging.sendTo(f.server, "AFK", f.name, away ? "1" : "0", "");
            }
            default -> doEdit(name, field, value);
        }
    }

    void applyLive(Fake f, String field) {
        switch (field) {
            case "reset" -> {
                Config.Rank rk = core.population.pickRank();
                f.prefix = rk.prefix; f.sortKey = rk.sortKey; f.suffix = rk.suffix == null ? "" : rk.suffix; f.rankName = rk.name;
                f.flag = core.tabList.pickFlag();
                f.personality = core.population.pickPersonality("");
                reloadSkin(f, f.name);
            }
            case "rank", "suffix", "flag", "personality" -> {
                if (ov(f.name, field) == null) restore(f, field); // override cleared
                applyOverrides(f);
            }
            case "skin" -> reloadSkin(f, ov(f.name, "skin") != null ? ov(f.name, "skin") : f.name);
            case "server" -> {
                String o = ov(f.name, "server");
                Optional<RegisteredServer> rs = o == null ? Optional.empty() : core.proxy.getServer(o);
                if (rs.isPresent() && !core.isAuth(o) && !rs.get().getServerInfo().getName().equalsIgnoreCase(f.server)) {
                    String next = rs.get().getServerInfo().getName();
                    core.messaging.sendTo(f.server, "LEAVE", f.name, "", "");
                    f.server = next;
                    core.messaging.sendTo(next, "JOIN", f.name, "", "");
                    for (Player p : core.proxy.getAllPlayers()) core.tabList.sync(p);
                }
            }
            default -> { }
        }
        for (Player p : core.proxy.getAllPlayers()) p.getTabList().getEntry(f.id).ifPresent(en -> en.setDisplayName(core.tabList.display(f)));
        core.messaging.broadcastState();
    }

    void restore(Fake f, String field) {
        switch (field) {
            case "rank" -> {
                Config.Rank rk = core.population.pickRank();
                f.prefix = rk.prefix; f.sortKey = rk.sortKey; f.suffix = rk.suffix == null ? "" : rk.suffix; f.rankName = rk.name;
            }
            case "suffix" -> {
                Config.Rank rk = core.population.rankFor(f.rankName);
                f.suffix = rk.suffix == null ? "" : rk.suffix;
            }
            case "flag" -> f.flag = core.tabList.pickFlag();
            case "personality" -> f.personality = core.population.pickPersonality("");
            default -> { }
        }
    }

    void reloadSkin(Fake f, String skinName) {
        core.skins.get(skinName).thenAccept(props -> {
            if (props.isEmpty()) return;
            f.profile = new GameProfile(f.id, f.name, props);
            for (Player p : core.proxy.getAllPlayers()) {
                if (p.getTabList().containsEntry(f.id)) p.getTabList().removeEntry(f.id);
                core.tabList.addEntry(p, f);
            }
        });
    }}
