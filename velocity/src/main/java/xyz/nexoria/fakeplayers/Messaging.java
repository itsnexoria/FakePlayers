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

public class Messaging extends Module {
    Messaging(FakePlayers core) { super(core); }

    String lastTeamsLogged = "";
    final Map<String, Long> lastBridge = new ConcurrentHashMap<>(); // server (lower) -> last heartbeat

    @Subscribe
    public void onBridgeMessage(PluginMessageEvent e) {
        if (!e.getIdentifier().equals(core.CHANNEL)) return;
        e.setResult(PluginMessageEvent.ForwardResult.handled()); // never forward to the client
        if (!(e.getSource() instanceof ServerConnection sc)) return; // ignore anything a client sends
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(e.getData()))) {
            String type = in.readUTF(), a = in.readUTF(), b = in.readUTF(), c = in.readUTF();
            Player p = sc.getPlayer();
            if (type.equals("HELLO")) { lastBridge.put(sc.getServerInfo().getName().toLowerCase(), System.currentTimeMillis()); return; }
            if (type.equals("AIASK")) { core.director.ask(sc.getServerInfo().getName(), a, b); return; }
            if (type.equals("NEW")) { core.chat.newPlayer(p, sc.getServerInfo().getName()); return; }
            if (type.equals("REACT")) { if (!core.tabList.unauthed.contains(p.getUniqueId())) core.chat.react(a, b, core.serverOf(p), c); return; }
            if (type.equals("EDIT")) { if (core.cfg.menu) { core.dbg("menu edit by %s: %s %s %s", p.getUsername(), a, b, c); if (!core.editor.allowed(p, b.equals("ctl") ? "ctl." + a : b)) { p.sendMessage(Component.text(core.lang.get("fp.nopermission"), NamedTextColor.RED)); return; } if (b.equals("ctl")) core.editor.control(p, a, c); else core.editor.menuEdit(a, b, c); } return; }
            if (!type.equals("AUTH")) return;
            core.dbg("auth report from bridge: %s -> %s", p.getUsername(), a.equals("1") ? "authenticated" : "NOT authenticated");
            core.tabList.pendingAuth.remove(p.getUniqueId());
            if (a.equals("1")) {
                if (core.tabList.unauthed.remove(p.getUniqueId())) core.proxy.getScheduler().buildTask(core, () -> core.tabList.sync(p)).delay(300, TimeUnit.MILLISECONDS).schedule();
            } else {
                core.tabList.unauthed.add(p.getUniqueId());
                core.tabList.hideFrom(p);
            }
        } catch (IOException ignored) { }
    }

    // ---------------------------------------------------------------- bridge messaging

    void sendTo(String server, String type, String a, String b, String c) {
        if (core.isAuth(server)) return;
        core.proxy.getServer(server).ifPresent(s -> push(s, type, a, b, c));
    }

    void push(RegisteredServer s, String type, String a, String b, String c) {
        boolean quiet = type.equals("STATE") || type.equals("TEAMS") || type.equals("ACTIVITY") || type.equals("FAKES");
        if (s.getPlayersConnected().isEmpty()) {
            if (!quiet) core.dbg("skip %s to %s: nobody online there to carry it", type, s.getServerInfo().getName());
            return;
        }
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bo);
            out.writeUTF(type); out.writeUTF(a); out.writeUTF(b); out.writeUTF(c);
            boolean ok = s.sendPluginMessage(core.CHANNEL, bo.toByteArray());
            if (!quiet) core.dbg("sent %s to %s (%s) a=%s b=%s", type, s.getServerInfo().getName(), ok ? "ok" : "FAILED", a, b);
        } catch (IOException ignored) { }
    }

    void broadcastState() {
        String actStr = core.tabPlaceholders.activityString();
        int actTotal = core.proxy.getPlayerCount() + core.fakes.size();
        String teams = !core.cfg.tab.sortTeams ? "" : core.fakes.stream().map(f -> f.name + ":" + f.sortKey).collect(Collectors.joining(","));
        if (!teams.equals(lastTeamsLogged)) { lastTeamsLogged = teams; core.dbg("sort teams -> bridges: %s", teams.isEmpty() ? "(none)" : teams); }
        String fakesStr = core.fakes.stream().map(f -> f.name + ";" + f.server + ";" + f.rankName + ";" + f.personality.name + ";" + f.latency).collect(Collectors.joining(","));
        String meta = "ranks=" + core.cfg.ranks.stream().map(r -> r.name).collect(Collectors.joining("|"))
                + ";pers=" + core.cfg.personalities.stream().map(p -> p.name).collect(Collectors.joining("|"))
                + ";state=" + core.editor.menuState()
                + ";maint=" + String.join("|", core.population.maintenance)
                + ";servers=" + core.proxy.getAllServers().stream().map(x -> x.getServerInfo().getName()).filter(x -> !core.isAuth(x)).collect(Collectors.joining("|"));
        for (RegisteredServer s : core.proxy.getAllServers()) {
            String sn = s.getServerInfo().getName();
            if (core.isAuth(sn)) continue;
            if (core.cfg.menu) push(s, "FAKES", fakesStr, meta, "");
            List<String> hereNames = core.fakes.stream().filter(f -> f.server.equalsIgnoreCase(sn)).map(f -> f.name).collect(Collectors.toList());
            push(s, "STATE", String.valueOf(core.fakes.size()), String.valueOf(hereNames.size()), String.join(",", hereNames));
            push(s, "TEAMS", teams, "", ""); // lets the bridge put fakes in TAB-style sort teams on every backend
            push(s, "ACTIVITY", actStr, String.valueOf(actTotal), ""); // per-server real+fake counts for PlaceholderAPI
        }
    }}
