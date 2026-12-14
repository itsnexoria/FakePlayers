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

class TabPlaceholders extends Module {
    TabPlaceholders(FakePlayers core) { super(core); }
    int onlineOk, onlineTried, tabTick;
 // just logged in, auth state not reported yet
    String lastOnlineLog = "";

    // ---------------------------------------------------------------- command

    // ---------------------------------------------------------------- TAB placeholders (reflection: TAB is optional)

    volatile boolean tabHooked;
    final Set<String> tabRegistered = ConcurrentHashMap.newKeySet();
    Method tabGetServer;

    Object tabPm;
    volatile boolean tabAbsent;

    void scheduleTabHook(int tries) {
        if (!core.cfg.tab.enabled || !core.cfg.tab.apiPlaceholders || tabAbsent) return;
        core.proxy.getScheduler().buildTask(core, () -> {
            if (tabHooked) checkTabReload(); else tryHookTab();
            if (tabHooked || tries < 30) scheduleTabHook(tabHooked ? 0 : tries + 1); // keep watching for /tab reload once hooked
        }).delay(tabHooked ? 5 : 2, TimeUnit.SECONDS).schedule();
    }

    /** /tab reload creates a new placeholder manager and drops API placeholders, so register them again. */
    void checkTabReload() {
        try {
            Class<?> api = Class.forName("me.neznamy.tab.api.TabAPI");
            Object inst = api.getMethod("getInstance").invoke(null);
            if (inst == null) return;
            Object cur = api.getMethod("getPlaceholderManager").invoke(inst);
            if (tabPm != null && cur != tabPm) {
                core.dbg("TAB was reloaded, registering placeholders again");
                tabHooked = false; tabRegistered.clear(); tryHookTab();
            } else if (++tabTick % 12 == 0 && tabRegServer != null && tabPm != null) {
                registerOnline(tabRegServer, tabPm); // re-assert once a minute in case TAB re-registered its own
            }
        } catch (Throwable ignored) { }
    }

    void tryHookTab() {
        if (tabHooked || !core.cfg.tab.enabled || !core.cfg.tab.apiPlaceholders) return;
        try {
            Class<?> api = Class.forName("me.neznamy.tab.api.TabAPI");
            Object inst = api.getMethod("getInstance").invoke(null);
            if (inst == null) { core.dbg("TAB hook: TabAPI not ready yet, retrying"); return; }
            Object pm = api.getMethod("getPlaceholderManager").invoke(inst);
            Class<?> pmType = Class.forName("me.neznamy.tab.api.placeholder.PlaceholderManager");
            tabGetServer = Class.forName("me.neznamy.tab.api.TabPlayer").getMethod("getServer");
            Method regServer = null, regPlayer = null;
            for (Method m : pmType.getMethods()) {
                if (m.getParameterCount() != 3 || m.getParameterTypes()[0] != String.class) continue;
                if (m.getName().equals("registerServerPlaceholder")) regServer = m;
                if (m.getName().equals("registerPlayerPlaceholder")) regPlayer = m;
            }
            if (regServer == null || regPlayer == null) {
                core.logger.warn("FakePlayers: TAB found but its placeholder API looks different (registerServerPlaceholder/registerPlayerPlaceholder missing). Send me your TAB version.");
                tabHooked = true;
                return;
            }
            Set<String> servers = new LinkedHashSet<>();
            for (RegisteredServer s : core.proxy.getAllServers()) servers.add(s.getServerInfo().getName().toLowerCase());
            for (String a : core.cfg.tab.aliases.keySet()) servers.add(a.toLowerCase());
            for (String prefix : core.cfg.tab.prefixes) {
                for (String sv : servers)
                    reg(regServer, pm, "%" + prefix + "_activity_" + sv + "%", (Supplier<Object>) () -> String.valueOf(activityOf(sv)));
                reg(regServer, pm, "%" + prefix + "_activity_total%", (Supplier<Object>) () -> String.valueOf(core.proxy.getPlayerCount() + core.fakes.size()));
                for (int i = 1; i <= core.cfg.tab.nameSlots; i++) {
                    final int idx = i;
                    reg(regPlayer, pm, "%" + prefix + "_name_" + i + "%", (Function<Object, Object>) p -> fakeAt(viewerServer(p), idx, true));
                    reg(regPlayer, pm, "%" + prefix + "_rawname_" + i + "%", (Function<Object, Object>) p -> fakeAt(viewerServer(p), idx, false));
                }
            }
            tabRegServer = regServer;
            registerOnline(regServer, pm);
            tabPm = pm;
            tabHooked = true;
            core.logger.info("FakePlayers: registered {} TAB placeholders (prefixes {})", tabRegistered.size(), core.cfg.tab.prefixes);
        } catch (ClassNotFoundException e) {
            core.dbg("TAB API not found, skipping TAB placeholders");
            tabAbsent = true;
            tabHooked = true;
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            core.dbg("TAB hook failed for now: %s", c.toString());
        }
    }

    boolean reg(Method m, Object pm, String id, Object fn) {
        if (!tabRegistered.add(id)) return false;
        try {
            m.invoke(pm, id, 1000, fn);
            return true;
        } catch (Throwable t) {
            tabRegistered.remove(id);
            Throwable c = t.getCause() != null ? t.getCause() : t;
            core.dbg("could not register %s: %s", id, c.toString());
            return false;
        }
    }

    Method tabRegServer;

    /** Replaces TAB's %online_<server>% and %online% so they include the fakes. */
    void registerOnline(Method regServer, Object pm) {
        if (!core.cfg.tab.overrideOnline) return;
        onlineOk = 0; onlineTried = 0;
        for (RegisteredServer s : core.proxy.getAllServers()) {
            String sv = s.getServerInfo().getName();
            String id = "%online_" + sv + "%";
            tabRegistered.remove(id);
            onlineTried++;
            if (reg(regServer, pm, id, (Supplier<Object>) () -> String.valueOf(activityOf(sv.toLowerCase())))) onlineOk++;
        }
        tabRegistered.remove("%online%");
        onlineTried++;
        if (reg(regServer, pm, "%online%", (Supplier<Object>) () -> String.valueOf(core.proxy.getPlayerCount() + core.fakes.size()))) onlineOk++;
        String res = onlineOk + "/" + onlineTried;
        if (!res.equals(lastOnlineLog)) { lastOnlineLog = res; core.dbg("took over %d of %d TAB %%online%% placeholders", onlineOk, onlineTried); }
    }

    String viewerServer(Object tabPlayer) {
        try {
            Object s = tabGetServer.invoke(tabPlayer);
            return s == null ? "" : s.toString();
        } catch (Throwable t) { return ""; }
    }

    String fakeAt(String server, int idx, boolean formatted) {
        List<Fake> here = core.fakes.stream().filter(f -> f.server.equalsIgnoreCase(server))
                .sorted(Comparator.comparing((Fake f) -> f.sortKey).thenComparing(f -> f.name.toLowerCase()))
                .collect(Collectors.toList());
        if (idx < 1 || idx > here.size()) return "";
        Fake f = here.get(idx - 1);
        return formatted ? f.prefix + f.name : f.name;
    }

    /** Real + fake players on a server; aliases (config tab.aliases) map a placeholder name to another server. */
    int activityOf(String key) {
        String target = key;
        if (core.proxy.getServer(key).isEmpty()) // aliases only apply to names that are not real servers
            for (Map.Entry<String, String> a : core.cfg.tab.aliases.entrySet()) if (a.getKey().equalsIgnoreCase(key)) target = a.getValue();
        final String t = target;
        int real = core.proxy.getServer(t).map(s -> s.getPlayersConnected().size()).orElse(0);
        return real + (int) core.fakes.stream().filter(f -> f.server.equalsIgnoreCase(t)).count();
    }

    String activityString() {
        Map<String, Integer> act = new LinkedHashMap<>();
        for (RegisteredServer s : core.proxy.getAllServers()) {
            String n = s.getServerInfo().getName().toLowerCase();
            act.put(n, activityOf(n));
        }
        for (String a : core.cfg.tab.aliases.keySet()) act.put(a.toLowerCase(), activityOf(a));
        return act.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(","));
    }}
