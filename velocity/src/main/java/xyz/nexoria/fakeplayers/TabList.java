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

public class TabList extends Module {
    TabList(FakePlayers core) { super(core); }

    // ping colour stops copied from the %ping% replacement table of the TAB config (green -> yellow -> orange -> red)
    static final int[][] PING_STOPS = {{0, 0x00BB35}, {50, 0x88EF35}, {100, 0xFFE344}, {150, 0xC97800}, {200, 0xFFAD33}, {250, 0xFF5733}, {300, 0xE62222}}; // swapped whole on reload
    final Set<UUID> unauthed = ConcurrentHashMap.newKeySet(); // reported by the Paper bridge (AuthMe)
    final Map<UUID, Long> pendingAuth = new ConcurrentHashMap<>();

    @Subscribe public void onLogin(PostLoginEvent e) {
        for (Fake f : core.fakes) if (f.name.equalsIgnoreCase(e.getPlayer().getUsername())) core.population.removeFake(f);
        pendingAuth.put(e.getPlayer().getUniqueId(), System.currentTimeMillis()); // hide fakes until the bridge says whether they're logged in (max 6s)
        delayedSync(e.getPlayer());
    }

    // ---------------------------------------------------------------- tab list

    void delayedSync(Player p) {
        core.proxy.getScheduler().buildTask(core, () -> sync(p)).delay(1500, TimeUnit.MILLISECONDS).schedule();
        core.proxy.getScheduler().buildTask(core, () -> sync(p)).delay(4, TimeUnit.SECONDS).schedule();
    }

    /** Tab lists are per server: a player sees only the fakes that are "on" the server they are connected to. */
    boolean onSameServer(Player p, Fake f) {
        String s = core.serverOf(p);
        return s != null && f.server.equalsIgnoreCase(s);
    }

    void sync(Player p) {
        if (!p.isActive()) return;
        for (Fake f : core.fakes) {
            try {
                if (onSameServer(p, f)) {
                    addEntry(p, f);
                } else if (p.getTabList().containsEntry(f.id)) {
                    p.getTabList().removeEntry(f.id);
                    core.dbg("tab: removed %s for %s (fake is on %s)", f.name, p.getUsername(), f.server);
                }
            } catch (Throwable t) { warn("sync " + f.name, t); }
        }
    }

    void addEntry(Player p, Fake f) {
        if (f.profile == null) { core.dbg("tab: skip %s (no profile)", f.name); return; }
        if (!visibleTo(p) || !onSameServer(p, f) || p.getTabList().containsEntry(f.id)) return;
        p.getTabList().addEntry(TabListEntry.builder()
                .tabList(p.getTabList())
                .profile(f.profile)
                .displayName(display(f))
                .latency(f.latency)
                .gameMode(0)
                .listed(true)
                .listOrder(core.cfg.tab.listOrder ? order(f.sortKey, f.name) : 0)
                .build());
        core.dbg("tab: added %s for %s", f.name, p.getUsername());
    }

    // Re-adds anything TAB or a server switch removed and makes latency drift like a real connection.
    private long lastWarn;
    private void warn(String what, Throwable t) {
        long now = System.currentTimeMillis();
        if (now - lastWarn < 30000) return;
        lastWarn = now;
        core.logger.warn("FakePlayers tab error ({}): {}", what, t.toString());
    }

    void keepAlive() {
      try {
        for (Fake f : core.fakes) {
            if (core.rnd(1, 100) <= 8) {
                int[] lat = core.cfg.latency;
                if (lat != null && lat.length > 1) f.latency = Math.max(lat[0], Math.min(lat[1], f.latency + core.rnd(-9, 9)));
                for (Player p : core.proxy.getAllPlayers()) p.getTabList().getEntry(f.id).ifPresent(en -> { en.setLatency(f.latency); en.setDisplayName(display(f)); });
            }
        }
      } catch (Throwable t) { warn("keepAlive", t); }
        for (Player p : core.proxy.getAllPlayers()) {
            try { if (visibleTo(p)) sync(p); else hideFrom(p); } catch (Throwable t) { warn("keepAlive " + p.getUsername(), t); }
        }
        try { applyOrder(); } catch (Throwable t) { warn("order", t); }
    }

    /** Higher shows first: rank decides, then the name, identically for fakes and real players. */
    private static int order(String sortKey, String name) {
        int rank;
        try { rank = 999 - Integer.parseInt(sortKey.trim()); } catch (RuntimeException e) { rank = 0; }
        int key = 0;
        for (int i = 0; i < 2; i++) {
            char c = i < name.length() ? Character.toLowerCase(name.charAt(i)) : 0;
            int v = c >= '0' && c <= '9' ? c - '0' + 1 : c == '_' ? 11 : c >= 'a' && c <= 'z' ? c - 'a' + 12 : 0;
            key = key * 38 + v;
        }
        return Math.max(0, rank) * 2000 + (1443 - key);
    }

    private String sortKeyOf(Player p) {
        String forced = null;
        for (var e : core.cfg.tab.playerRanks.entrySet()) if (e.getKey().equalsIgnoreCase(p.getUsername())) forced = e.getValue();
        String best = null, fallback = "900";
        for (Config.Rank r : core.cfg.ranks) {
            if (r.name.equalsIgnoreCase("default")) fallback = r.sortKey;
            if (forced != null) {
                if (r.name.equalsIgnoreCase(forced)) return r.sortKey;
                continue;
            }
            String perm = r.permission == null || r.permission.isBlank() ? "group." + r.name.toLowerCase() : r.permission;
            if (p.getPermissionValue(perm) == Tristate.TRUE && (best == null || order(r.sortKey, "") > order(best, ""))) best = r.sortKey;
        }
        return best != null ? best : fallback;
    }

    private void applyOrder() {
        if (!core.cfg.tab.listOrder) return;
        Map<UUID, Integer> want = new HashMap<>();
        for (Player p : core.proxy.getAllPlayers()) want.put(p.getUniqueId(), order(sortKeyOf(p), p.getUsername()));
        for (Fake f : core.fakes) want.put(f.id, order(f.sortKey, f.name));
        for (Player viewer : core.proxy.getAllPlayers())
            want.forEach((id, o) -> viewer.getTabList().getEntry(id).ifPresent(en -> { if (en.getListOrder() != o) en.setListOrder(o); }));
    }

    void hideFrom(Player p) {
        for (Fake f : core.fakes) if (p.getTabList().containsEntry(f.id)) p.getTabList().removeEntry(f.id);
    }

    /** A player sees fakes only on a non-auth server and once the bridge hasn't flagged them as unauthenticated. */
    boolean visibleTo(Player p) {
        Long since = pendingAuth.get(p.getUniqueId());
        if (since != null) {
            if (System.currentTimeMillis() - since < 6000) return false;
            pendingAuth.remove(p.getUniqueId());
        }
        String s = core.serverOf(p);
        return s != null && !core.isAuth(s) && !unauthed.contains(p.getUniqueId());
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent e) { unauthed.remove(e.getPlayer().getUniqueId()); pendingAuth.remove(e.getPlayer().getUniqueId()); }

    // ---------------------------------------------------------------- tab name look

    /** Builds the tab name exactly like the real players' TAB format (ping text, flag, name, suffix). */
    Component display(Fake f) {
        String s = core.cfg.tab.nameFormat
                .replace("{ping}", "&#" + pingHex(f.latency) + f.latency + "ms ")
                .replace("{flag}", f.flag == null ? "" : f.flag)
                .replace("{prefix}", f.prefix == null ? "" : f.prefix)
                .replace("{name}", f.name)
                .replace("{suffix}", f.suffix == null ? "" : f.suffix);
        return LEGACY_HEX.deserialize(s);
    }

    static String pingHex(int ms) {
        if (ms >= 300) return "E62222";
        for (int i = 0; i < PING_STOPS.length - 1; i++) {
            int a = PING_STOPS[i][0], b = PING_STOPS[i + 1][0];
            if (ms >= a && ms <= b) {
                double t = (ms - a) / (double) (b - a);
                int c1 = PING_STOPS[i][1], c2 = PING_STOPS[i + 1][1];
                int r = (int) Math.round(((c1 >> 16) & 255) + (((c2 >> 16) & 255) - ((c1 >> 16) & 255)) * t);
                int g = (int) Math.round(((c1 >> 8) & 255) + (((c2 >> 8) & 255) - ((c1 >> 8) & 255)) * t);
                int bl = (int) Math.round((c1 & 255) + ((c2 & 255) - (c1 & 255)) * t);
                return String.format("%02X%02X%02X", r, g, bl);
            }
        }
        return "00BB35";
    }

    String pickFlag() {
        List<String> fl = core.cfg.tab.flags;
        return fl == null || fl.isEmpty() ? "" : fl.get(core.rnd(0, fl.size() - 1));
    }}
