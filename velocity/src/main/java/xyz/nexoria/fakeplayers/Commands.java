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

class Commands extends Module {
    Commands(FakePlayers core) { super(core); }


    /** /glist that counts and lists fakes like real players. */
    class GlistCmd implements SimpleCommand {
        @Override
        public void execute(Invocation inv) {
            CommandSource src = inv.source();
            String[] a = inv.arguments();
            if (a.length == 0) {
                total(src);
                src.sendMessage(Component.text(core.lang.get("glist.hint"), NamedTextColor.YELLOW));
            } else if (a[0].equalsIgnoreCase("all")) {
                List<RegisteredServer> all = new ArrayList<>(core.proxy.getAllServers());
                all.sort(Comparator.comparing(s -> s.getServerInfo().getName().toLowerCase()));
                for (RegisteredServer s : all) line(src, s.getServerInfo().getName());
                total(src);
            } else {
                Optional<RegisteredServer> rs = core.proxy.getServer(a[0]);
                if (rs.isEmpty()) src.sendMessage(Component.text(core.lang.get("server.nosuch", a[0]), NamedTextColor.RED));
                else line(src, rs.get().getServerInfo().getName());
            }
        }

        private void total(CommandSource src) {
            int n = core.proxy.getPlayerCount() + core.fakes.size();
            src.sendMessage(Component.text(core.lang.get(n == 1 ? "glist.total.one" : "glist.total.many", n), NamedTextColor.YELLOW));
        }

        private void line(CommandSource src, String server) {
            List<String> here = new ArrayList<>();
            for (Player p : core.proxy.getAllPlayers()) if (server.equalsIgnoreCase(core.serverOf(p))) here.add(p.getUsername());
            for (Fake f : core.fakes) if (f.server.equalsIgnoreCase(server)) here.add(f.name);
            here.sort(String.CASE_INSENSITIVE_ORDER);
            src.sendMessage(Component.text("[" + server + "] ", NamedTextColor.DARK_AQUA)
                    .append(Component.text("(" + here.size() + "): ", NamedTextColor.GRAY))
                    .append(Component.text(String.join(", ", here), NamedTextColor.WHITE)));
        }

        @Override
        public List<String> suggest(Invocation inv) {
            List<String> out = new ArrayList<>(List.of("all"));
            for (RegisteredServer s : core.proxy.getAllServers()) out.add(s.getServerInfo().getName());
            return out;
        }

        @Override
        public boolean hasPermission(Invocation inv) { return inv.source().getPermissionValue("velocity.command.glist") == Tristate.TRUE; }
    }

    /** /server whose hover counts include fakes (connecting works like Velocity's own command). */
    class ServerCmd implements SimpleCommand {
        @Override
        public void execute(Invocation inv) {
            if (!(inv.source() instanceof Player p)) {
                inv.source().sendMessage(Component.text(core.lang.get("server.onlyplayers"), NamedTextColor.RED));
                return;
            }
            String[] a = inv.arguments();
            if (a.length == 0) { list(p); return; }
            Optional<RegisteredServer> rs = core.proxy.getServer(a[0]);
            if (rs.isEmpty()) { p.sendMessage(Component.text(core.lang.get("server.nosuch", a[0]), NamedTextColor.RED)); return; }
            String cur = core.serverOf(p);
            if (cur != null && cur.equalsIgnoreCase(rs.get().getServerInfo().getName())) {
                p.sendMessage(Component.text(core.lang.get("server.already"), NamedTextColor.RED));
                return;
            }
            p.createConnectionRequest(rs.get()).fireAndForget();
        }

        private void list(Player p) {
            String cur = core.serverOf(p);
            p.sendMessage(Component.text(core.lang.get("server.current", cur == null ? core.lang.get("server.unknown") : cur), NamedTextColor.YELLOW));
            List<RegisteredServer> all = new ArrayList<>(core.proxy.getAllServers());
            all.sort(Comparator.comparing(s -> s.getServerInfo().getName().toLowerCase()));
            Component line = Component.text(core.lang.get("server.available"), NamedTextColor.YELLOW);
            boolean first = true;
            for (RegisteredServer s : all) {
                String n = s.getServerInfo().getName();
                int count = (int) core.proxy.getAllPlayers().stream().filter(x -> n.equalsIgnoreCase(core.serverOf(x))).count()
                        + (int) core.fakes.stream().filter(f -> f.server.equalsIgnoreCase(n)).count();
                boolean here = n.equalsIgnoreCase(cur);
                Component hover = Component.text(core.lang.get(here ? "server.hover.here" : "server.hover.click") + "\n")
                        .append(Component.text(core.lang.get(count == 1 ? "server.players.one" : "server.players.many", count), NamedTextColor.GRAY));
                Component btn = Component.text("[" + n + "]", here ? NamedTextColor.GREEN : NamedTextColor.GRAY)
                        .hoverEvent(HoverEvent.showText(hover))
                        .clickEvent(ClickEvent.runCommand("/server " + n));
                line = line.append(first ? Component.empty() : Component.space()).append(btn);
                first = false;
            }
            p.sendMessage(line);
        }

        @Override
        public List<String> suggest(Invocation inv) {
            List<String> out = new ArrayList<>();
            for (RegisteredServer s : core.proxy.getAllServers()) out.add(s.getServerInfo().getName());
            return out;
        }

        @Override
        public boolean hasPermission(Invocation inv) { return inv.source().getPermissionValue("velocity.command.server") != Tristate.FALSE; }
    }

    /** /aioptout: keeps the player's chat away from AI providers (scripted replies only). */
    class OptOutCmd implements SimpleCommand {
        @Override
        public void execute(Invocation inv) {
            if (!(inv.source() instanceof Player p)) return;
            boolean out = core.ai.toggleOptOut(p.getUsername());
            p.sendMessage(Component.text(core.lang.get(out ? "privacy.optout" : "privacy.optin"), NamedTextColor.YELLOW));
        }
        @Override
        public boolean hasPermission(Invocation inv) { return true; }
    }
    class Cmd implements SimpleCommand {
        private final List<String> subs = List.of("list", "count", "status", "add", "remove", "say", "edit", "info", "discord", "restart", "maintenance", "pause", "resume", "reload", "tabhook", "clear", "afk", "ai", "reroll", "validate");

        @Override
        public void execute(Invocation inv) {
            var src = inv.source();
            String[] a = inv.arguments();
            String sub = a.length == 0 ? "list" : a[0].toLowerCase();
            if (!can(src, sub)) { src.sendMessage(Component.text(core.lang.get("fp.nopermission"), NamedTextColor.RED)); return; }
            switch (sub) {
                case "validate" -> {
                    List<String> rep = core.storage.audit();
                    src.sendMessage(Component.text(rep.isEmpty() ? core.lang.get("fp.validate.ok") : core.lang.get("fp.validate.issues", rep.size()), rep.isEmpty() ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
                    for (String line : rep) src.sendMessage(Component.text("- " + line, NamedTextColor.YELLOW));
                }
                case "list" -> src.sendMessage(Component.text("Fake players (" + core.fakes.size() + "): " +
                        core.fakes.stream().map(f -> f.name + "@" + f.server).collect(Collectors.joining(", "))));
                case "count" -> src.sendMessage(Component.text("Fake: " + core.fakes.size() + " | target now: " + core.population.target() + " | real: " + core.proxy.getPlayerCount() + (core.paused ? " | PAUSED" : "")));
                case "status" -> status(src);
                case "reroll" -> {
                    if (a.length < 2) { src.sendMessage(Component.text("/fp reroll <name|all>  (new rank, flag and personality on the next join)")); return; }
                    core.history.reroll(a[1].equalsIgnoreCase("all") ? null : a[1]);
                    src.sendMessage(Component.text("Rerolled " + a[1] + ". Takes effect when they next join."));
                }
                case "ai" -> {
                    if (a.length > 1 && a[1].equalsIgnoreCase("test")) {
                        src.sendMessage(Component.text("Testing..."));
                        core.ai.complete("Answer in five words.", "Say hello.", false,
                                r -> src.sendMessage(Component.text(r == null ? "No provider answered, scripted lines will be used." : "AI replied: " + r)));
                    } else {
                        for (String line : core.ai.describe()) src.sendMessage(Component.text(line));
                    }
                }
                case "reload" -> {
                    core.storage.load();
                    List<String> w = core.storage.warnings;
                    src.sendMessage(Component.text("FakePlayers reloaded" + (w.isEmpty() ? "." : " with " + w.size() + " warning(s):")));
                    for (String line : w) src.sendMessage(Component.text("- " + line, NamedTextColor.YELLOW));
                }
                case "tabhook" -> {
                    if (!core.cfg.tab.apiPlaceholders) {
                        src.sendMessage(Component.text("TAB API placeholders are off (tab.apiPlaceholders=false)."));
                    } else {
                        core.tabPlaceholders.tabHooked = false; core.tabPlaceholders.tabRegistered.clear(); core.tabPlaceholders.tryHookTab();
                        src.sendMessage(Component.text(core.tabPlaceholders.tabHooked ? "TAB placeholders registered: " + core.tabPlaceholders.tabRegistered.size() + (core.cfg.tab.overrideOnline ? " | %online% taken over: " + core.tabPlaceholders.onlineOk + "/" + core.tabPlaceholders.onlineTried : "") : "TAB hook not ready (see console, debug on)."));
                    }
                }
                case "pause" -> { core.paused = true; src.sendMessage(Component.text(core.lang.get("fp.paused"))); }
                case "resume" -> { core.paused = false; src.sendMessage(Component.text(core.lang.get("fp.resumed"))); }
                case "add" -> {
                    if (a.length < 2) { src.sendMessage(Component.text("/fakeplayers add <name>")); return; }
                    src.sendMessage(Component.text(core.lang.get(core.population.addFake(a[1], false) ? "fp.adding" : "fp.cantadd", a[1])));
                }
                case "remove" -> {
                    if (a.length < 2) { src.sendMessage(Component.text("/fakeplayers remove <name>")); return; }
                    core.fakes.stream().filter(f -> f.name.equalsIgnoreCase(a[1])).findFirst().ifPresentOrElse(
                            f -> { core.population.removeFake(f); src.sendMessage(Component.text(core.lang.get("fp.removed", f.name))); },
                            () -> src.sendMessage(Component.text(core.lang.get("fp.nosuchfake"))));
                }
                case "say" -> {
                    if (a.length < 3) { src.sendMessage(Component.text("/fakeplayers say <name> <message>")); return; }
                    String msg = String.join(" ", Arrays.copyOfRange(a, 2, a.length));
                    core.fakes.stream().filter(f -> f.name.equalsIgnoreCase(a[1])).findFirst().ifPresentOrElse(
                            f -> core.messaging.sendTo(f.server, "CHAT", f.prefix, f.name, msg),
                            () -> src.sendMessage(Component.text(core.lang.get("fp.nosuchfake"))));
                }
                case "edit" -> core.editor.editFake(src, a);
                case "clear" -> {
                    int n = core.fakes.size();
                    for (Fake f : new ArrayList<>(core.fakes)) core.population.removeFake(f);
                    src.sendMessage(Component.text("Removed " + n + " fakes." + (core.paused ? "" : " They refill over time; /fp pause stops that.")));
                }
                case "afk" -> {
                    Fake f = a.length < 2 ? null : core.fakes.stream().filter(x -> x.name.equalsIgnoreCase(a[1])).findFirst().orElse(null);
                    if (f == null) { src.sendMessage(Component.text("/fp afk <name>  (toggles an online fake)")); return; }
                    boolean away = !f.afk();
                    f.afkUntil = away ? System.currentTimeMillis() + Math.max(1, core.range(core.cfg.afk.durationSeconds)) * 1000L : 0;
                    core.messaging.sendTo(f.server, "AFK", f.name, away ? "1" : "0", "");
                    src.sendMessage(Component.text(f.name + (away ? " is now AFK." : " is back.")));
                }
                case "info" -> {
                    if (a.length < 2) { src.sendMessage(Component.text("/fp info <name>")); return; }
                    Fake f = core.fakes.stream().filter(x -> x.name.equalsIgnoreCase(a[1])).findFirst().orElse(null);
                    Map<String, String> o = core.editor.overrides.get(a[1].toLowerCase());
                    if (f == null) {
                        src.sendMessage(Component.text("No such fake online. Saved overrides: " + (o == null ? "none" : o)));
                    } else {
                        src.sendMessage(Component.text(f.name + " | server " + f.server + " | rank prefix '" + f.prefix + "' sortKey " + f.sortKey
                                + " | suffix '" + f.suffix + "' | flag '" + f.flag + "' | personality " + f.personality.name + " | ping " + f.latency + "ms"));
                        src.sendMessage(Component.text("Overrides: " + (o == null ? "none" : o)));
                        src.sendMessage(Component.text("History: " + core.history.describe(f.name) + (f.afk() ? " | AFK" : "")));
                    }
                }
                case "discord" -> {
                    core.discord.discordLast.clear(); core.discord.discordName.clear(); core.discord.discordBackoffUntil = 0;
                    core.discord.updateDiscord();
                    src.sendMessage(Component.text(core.cfg.discord.enabled ? "Discord update sent (see console, debug on)." : "Discord updates are off (discord.enabled=false in config.json)."));
                }
                case "restart" -> {
                    if (a.length < 2) { src.sendMessage(Component.text("/fp restart <server>  (fakes leave in a wave, rejoin after " + core.cfg.restarts.simulateSeconds + "s)")); return; }
                    Optional<RegisteredServer> rs = core.proxy.getServer(a[1]);
                    if (rs.isEmpty()) { src.sendMessage(Component.text("No such server.")); return; }
                    String sn = rs.get().getServerInfo().getName();
                    core.population.restartWave(sn);
                    src.sendMessage(Component.text("Simulating a restart of " + sn + "."));
                }
                case "maintenance" -> {
                    if (a.length < 3) { src.sendMessage(Component.text("/fp maintenance <server> <on|off>  (no fakes there while on)")); return; }
                    String sn = a[1].toLowerCase();
                    if (!a[2].equalsIgnoreCase("on") && !a[2].equalsIgnoreCase("off")) { src.sendMessage(Component.text("Use on or off.")); return; }
                    if (a[2].equalsIgnoreCase("on")) {
                        core.population.maintenance.add(sn);
                        for (Fake f : new ArrayList<>(core.fakes)) if (f.server.equalsIgnoreCase(sn))
                            core.proxy.getScheduler().buildTask(core, () -> core.population.removeFake(f)).delay(core.range(core.cfg.restarts.leaveWaveSeconds), TimeUnit.SECONDS).schedule();
                    } else core.population.maintenance.remove(sn);
                    core.population.saveMaintenance();
                    src.sendMessage(Component.text("Maintenance for " + a[1] + ": " + a[2]));
                }
                default -> src.sendMessage(Component.text("Subcommands: " + String.join(", ", subs)));
            }
        }

        void status(CommandSource src) {
            long now = System.currentTimeMillis();
            long afk = core.fakes.stream().filter(Fake::afk).count();
            src.sendMessage(Component.text("Fakes " + core.fakes.size() + " (AFK " + afk + ", joining " + core.pending.size() + ") | target "
                    + core.population.target() + " | real " + core.proxy.getPlayerCount() + (core.paused ? " | PAUSED" : ""), NamedTextColor.YELLOW));
            for (RegisteredServer s : core.proxy.getAllServers()) {
                String n = s.getServerInfo().getName();
                long here = core.fakes.stream().filter(f -> f.server.equalsIgnoreCase(n)).count();
                Long seen = core.messaging.lastBridge.get(n.toLowerCase());
                String bridge = core.isAuth(n) ? "auth server, not checked"
                        : s.getPlayersConnected().isEmpty() ? "unknown (nobody online)"
                        : seen != null && now - seen < 20000 ? "ok" : "NO REPLY (check the bridge jar)";
                src.sendMessage(Component.text(n + ": " + here + " fake, " + s.getPlayersConnected().size() + " real | bridge: " + bridge
                        + (core.population.available(n) ? "" : " | down/maintenance")));
            }
            TabPlaceholders t = core.tabPlaceholders;
            String tab = !core.cfg.tab.enabled || !core.cfg.tab.apiPlaceholders ? "off in config" : t.tabAbsent ? "not installed"
                    : !t.tabHooked ? "not hooked yet" : t.tabRegistered.isEmpty() ? "API mismatch (see console)" : "ok, " + t.tabRegistered.size() + " placeholders";
            src.sendMessage(Component.text("TAB: " + tab));
        }

        @Override
        public List<String> suggest(Invocation inv) {
            String[] a = inv.arguments();
            String typed = a.length == 0 ? "" : a[a.length - 1].toLowerCase();
            return options(a).stream().filter(o -> o.toLowerCase().startsWith(typed)).collect(Collectors.toList());
        }

        private List<String> options(String[] a) {
            if (a.length <= 1) return subs;
            if (a.length == 2 && List.of("remove", "say", "edit", "info", "afk").contains(a[0].toLowerCase()))
                return core.fakes.stream().map(f -> f.name).collect(Collectors.toList());
            if (a.length == 3 && a[0].equalsIgnoreCase("edit")) return core.editor.EDIT_FIELDS;
            if (a.length == 4 && a[0].equalsIgnoreCase("edit")) {
                switch (a[2].toLowerCase()) {
                    case "rank": return core.cfg.ranks.stream().map(r -> r.name).collect(Collectors.toList());
                    case "personality": return core.cfg.personalities.stream().map(p -> p.name).collect(Collectors.toList());
                    case "server": return core.proxy.getAllServers().stream().map(s -> s.getServerInfo().getName()).collect(Collectors.toList());
                    default: return List.of();
                }
            }
            return List.of();
        }

        @Override
        public boolean hasPermission(Invocation inv) { var s = inv.source(); return subs.stream().anyMatch(x -> can(s, x)); }
        /** fakeplayers.admin allows every subcommand; otherwise fakeplayers.cmd.<sub> (wildcards work through your permission plugin). */
        private boolean can(CommandSource s, String sub) {
            return s.hasPermission("fakeplayers.admin") || s.hasPermission("fakeplayers.cmd." + sub);
        }
    }}
