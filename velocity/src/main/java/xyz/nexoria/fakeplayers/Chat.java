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

public class Chat extends Module {
    Chat(FakePlayers core) { super(core); }
// {name, prefix|"", skin}
    final List<String[]> chatLines = new CopyOnWriteArrayList<>();  // {server|"", line}
    volatile Map<String, List<String>> rules = new LinkedHashMap<>();
    volatile long lastReact;

    @Subscribe
    public void onSwitch(ServerPostConnectEvent e) {
        Player p = e.getPlayer();
        core.tabList.delayedSync(p);
        String cur = core.serverOf(p);
        boolean fromAuth = e.getPreviousServer() == null || core.isAuth(e.getPreviousServer().getServerInfo().getName());
        if (fromAuth && cur != null && !core.isAuth(cur)) firstServer.put(p.getUniqueId(), cur);
        if (fromAuth && cur != null && !core.isAuth(cur) && core.cfg.chat.enabled) {
            if (newcomers.remove(p.getUniqueId())) welcome(p); else greet(p);
        }
    }

    @Subscribe(order = PostOrder.LAST)
    public void onChat(PlayerChatEvent e) {
        if (!core.cfg.chat.enabled || !core.cfg.chat.reactToPlayers || core.paused || !e.getResult().isAllowed()) return; // blocked/muted chat gets no replies
        String at = core.serverOf(e.getPlayer());
        if (at == null || core.isAuth(at) || core.tabList.unauthed.contains(e.getPlayer().getUniqueId())) return;
        core.ai.remember(at, e.getPlayer().getUsername(), e.getMessage());
        long now = System.currentTimeMillis();
        if (now - lastReact < core.cfg.chat.reactCooldownSeconds * 1000L) return;
        String server = core.serverOf(e.getPlayer());
        if (server == null || core.isAuth(server) || core.tabList.unauthed.contains(e.getPlayer().getUniqueId())) return;
        String msg = " " + e.getMessage().toLowerCase().replaceAll("[^a-z0-9' ]", " ").replaceAll(" +", " ").trim() + " ";
        for (Fake f : core.fakes) { // someone says a fake's name
            String nm = " " + f.name.toLowerCase().replaceAll("[^a-z0-9' ]", " ") + " ";
            if (!f.afk() && f.server.equalsIgnoreCase(server) && msg.contains(nm) && core.rnd(1, 100) <= core.cfg.chat.mentionReplyPercent) {
                lastReact = now;
                List<String> rep = rulesFor(server).getOrDefault("@mention", List.of("yeah?", "what", "?", "hm", "sup %player%", "yo", "%player% ?", "whats up"));
                respond(f, e.getMessage(), e.getPlayer().getUsername(), fresh(rep).replace("%player%", e.getPlayer().getUsername()), core.cfg.chat.reactDelaySeconds);
                return;
            }
        }
        for (Map.Entry<String, List<String>> r : rulesFor(server).entrySet()) {
            if (r.getKey().startsWith("@")) continue;
            for (String kw : r.getKey().split(",")) {
                kw = kw.trim().toLowerCase().replaceAll("[^a-z0-9' ]", " ").replaceAll(" +", " ").trim(); // same cleaning as the message
                if (kw.isEmpty() || !msg.contains(" " + kw + " ")) continue;
                if (core.rnd(1, 100) > core.cfg.chat.reactPercent) return;
                lastReact = now;
                answer(server, e.getMessage(), e.getPlayer().getUsername(), fresh(r.getValue()).replace("%player%", e.getPlayer().getUsername()));
                return;
            }
        }
        if (core.ai.on() && core.rnd(1, 100) <= core.cfg.ai.unpromptedPercent) {
            lastReact = now;
            answer(server, e.getMessage(), e.getPlayer().getUsername(), "");
        }
    }

    Fake pickTalker(List<Fake> pool) {
        int total = 0;
        for (Fake f : pool) total += Math.max(1, f.personality.talkative);
        int x = core.rnd(1, total), acc = 0;
        for (Fake f : pool) { acc += Math.max(1, f.personality.talkative); if (x <= acc) return f; }
        return pool.get(0);
    }

    // ---------------------------------------------------------------- chat

    void scheduleAmbient() {
        core.proxy.getScheduler().buildTask(core, () -> {
            try {
                List<Fake> online = core.fakes.stream().filter(f -> !f.afk() && watched(f.server)).collect(Collectors.toList());
                if (core.cfg.chat.enabled && !core.paused && !online.isEmpty()) {
                    Fake f = pickTalker(online);
                    List<String> lines = new ArrayList<>();
                    for (String[] l : chatLines) if (l[0].isEmpty() || l[0].equalsIgnoreCase(f.server)) lines.add(l[1]);
                    if (!lines.isEmpty()) {
                        String line = fresh(lines);
                        core.ai.ambient(f, line, t -> {
                            chat(f, t);
                            converse(f, t, 0);
                        });
                    }
                }
            } finally { scheduleAmbient(); }
        }).delay(Math.max(5, core.range(core.cfg.chat.ambientEverySeconds)), TimeUnit.SECONDS).schedule();
    }

    /** Whether a real player is there to see it (nothing can be delivered to an empty server). */
    boolean watched(String server) {
        return core.proxy.getServer(server).map(s -> !s.getPlayersConnected().isEmpty()).orElse(false);
    }

    @Subscribe
    public void onQuit(DisconnectEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        lastMsg.remove(id); firstServer.remove(id); newcomers.remove(id); welcomed.remove(id);
    }

    /** Responses for a server: its "server:key" lines first (replacing the global key), then the global ones. */
    Map<String, List<String>> rulesFor(String server) {
        Map<String, List<String>> own = new LinkedHashMap<>(), global = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> r : rules.entrySet()) {
            int i = r.getKey().indexOf(':');
            if (i > 0 && core.proxy.getServer(r.getKey().substring(0, i)).isPresent()) {
                if (r.getKey().substring(0, i).equalsIgnoreCase(server)) own.put(r.getKey().substring(i + 1).trim(), r.getValue());
            } else {
                global.put(r.getKey(), r.getValue());
            }
        }
        global.forEach(own::putIfAbsent);
        return own;
    }

    // ---------------------------------------------------------------- first-time players

    private final Map<UUID, String> firstServer = new ConcurrentHashMap<>();
    private final Set<UUID> newcomers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> welcomed = ConcurrentHashMap.newKeySet();

    /** The bridge says this player never played there; only trusted from the first server of the session. */
    void newPlayer(Player p, String from) {
        if (!from.equalsIgnoreCase(firstServer.get(p.getUniqueId()))) return;
        firstServer.remove(p.getUniqueId());
        newcomers.add(p.getUniqueId());
        String cur = core.serverOf(p);
        if (cur != null && !core.isAuth(cur) && newcomers.remove(p.getUniqueId())) welcome(p);
    }

    private void welcome(Player p) {
        Config.Chat c = core.cfg.chat;
        String server = core.serverOf(p);
        if (server == null || !c.enabled || !c.welcomeNew || core.paused) return;
        List<Fake> here = fakes.stream().filter(f -> !f.afk() && f.server.equalsIgnoreCase(server)).collect(Collectors.toList());
        if (here.isEmpty()) return;
        welcomed.add(p.getUniqueId());
        Collections.shuffle(here);
        List<String> lines = rulesFor(server).getOrDefault("@welcome", List.of("welcome %player%!", "welcome %player%", "hey %player% welcome", "o/ welcome"));
        int n = Math.min(here.size(), core.rnd(1, Math.max(1, c.welcomeMaxFakes))), delay = core.rnd(2, 5);
        for (int i = 0; i < n; i++) {
            sayAs(here.get(i), lines, p.getUsername(), new int[]{delay, delay});
            delay += core.rnd(2, 6);
        }
    }

    void greet(Player p) {
        if (core.rnd(1, 100) > core.cfg.chat.greetPercent) return;
        core.proxy.getScheduler().buildTask(core, () -> {
            String server = core.serverOf(p);
            if (server == null || welcomed.contains(p.getUniqueId())) return; // newcomers get the welcome instead
            List<String> g = rulesFor(server).get("@join");
            if (g != null) say(server, g, p.getUsername(), new int[]{0, 0});
        }).delay(core.range(core.cfg.chat.greetDelaySeconds), TimeUnit.SECONDS).schedule();
    }

    void say(String server, List<String> replies, String player, int[] delay) {
        List<Fake> here = core.fakes.stream().filter(f -> !f.afk() && f.server.equalsIgnoreCase(server)).collect(Collectors.toList());
        if (here.isEmpty() || replies.isEmpty()) return;
        Fake f = pickTalker(here);
        String text = fresh(replies).replace("%player%", player);
        core.proxy.getScheduler().buildTask(core, () -> { if (core.fakes.contains(f)) chat(f, text); }).delay(Math.max(0, core.range(delay)), TimeUnit.SECONDS).schedule();
    }

    private final Deque<String> recent = new ArrayDeque<>();

    /** A random line that wasn't used lately, so chat doesn't repeat itself. */
    synchronized String fresh(List<String> lines) {
        if (lines.isEmpty()) return "";
        List<String> unused = lines.stream().filter(l -> !recent.contains(l)).collect(Collectors.toList());
        String s = pick(unused.isEmpty() ? lines : unused);
        recent.add(s);
        if (recent.size() > 15) recent.poll();
        return s;
    }

    private void answer(String server, String said, String player, String fallback) {
        List<Fake> here = fakes.stream().filter(f -> !f.afk() && f.server.equalsIgnoreCase(server)).collect(Collectors.toList());
        if (!here.isEmpty()) respond(pickTalker(here), said, player, fallback, core.cfg.chat.reactDelaySeconds);
    }

    private void respond(Fake f, String said, String player, String fallback, int[] delay) {
        core.proxy.getScheduler().buildTask(core, () -> {
            if (fakes.contains(f)) core.ai.reply(f, said, player, fallback, text -> chat(f, text));
        }).delay(Math.max(0, core.range(delay)), TimeUnit.SECONDS).schedule();
    }

    void chat(Fake f, String text) {
        core.ai.remember(f.server, f.name, text);
        core.messaging.sendTo(f.server, "CHAT", f.prefix, f.name, style(f, text));
    }

    String style(Fake f, String text) {
        Config.Personality p = f.personality;
        String t = text;
        if (p.lowercase) t = t.toLowerCase();
        else if (p.capitalize && !t.isEmpty()) t = Character.toUpperCase(t.charAt(0)) + t.substring(1);
        if (!p.punctuation) t = t.replaceAll("[.!?]+$", "");
        else if (p.capitalize && !t.isEmpty() && !t.matches(".*[.!?]$")) t += ".";
        if (p.stretch && core.rnd(1, 100) <= 45) t += "!".repeat(core.rnd(1, 3));
        if (p.suffixes != null && !p.suffixes.isEmpty() && core.rnd(1, 100) <= p.suffixPercent)
            t += " " + p.suffixes.get(core.rnd(0, p.suffixes.size() - 1));
        int typo = p.typoPercent >= 0 ? p.typoPercent : core.cfg.chat.typoPercent;
        if (core.rnd(1, 100) <= typo && t.length() > 4) {
            int i = core.rnd(1, t.length() - 3);
            char[] c = t.toCharArray();
            char x = c[i]; c[i] = c[i + 1]; c[i + 1] = x;
            t = new String(c);
        }
        return t;
    }

    void scheduleEvents() {
        core.proxy.getScheduler().buildTask(core, () -> {
            try {
                Config.Events ev = core.cfg.events;
                if (ev.enabled && !core.paused && !core.fakes.isEmpty()) {
                    List<Fake> pool = core.fakes.stream()
                            .filter(f -> !f.afk() && watched(f.server))
                            .filter(f -> ev.servers.stream().anyMatch(sv -> sv.equalsIgnoreCase(f.server)))
                            .collect(Collectors.toList());
                    if (!pool.isEmpty()) {
                        Fake f = pool.get(core.rnd(0, pool.size() - 1));
                        boolean death = core.rnd(1, 100) <= ev.deathPercent;
                        List<String> keys = death ? ev.deathKeys : ev.advancementKeys;
                        if (!keys.isEmpty()) core.messaging.sendTo(f.server, "EVENT", death ? "DEATH" : "ADV", f.name, keys.get(core.rnd(0, keys.size() - 1)));
                    }
                }
            } finally { scheduleEvents(); }
        }).delay(Math.max(5, core.range(core.cfg.events.everySeconds)), TimeUnit.SECONDS).schedule();
    }

    void scheduleVotes() {
        core.proxy.getScheduler().buildTask(core, () -> {
            try {
                Config.Votes v = core.cfg.votes;
                if (v.enabled && !core.paused && !core.fakes.isEmpty() && !v.sites.isEmpty()) startVoteSession(v);
            } finally { scheduleVotes(); }
        }).delay(Math.max(5, core.range(core.cfg.votes.everySeconds)), TimeUnit.SECONDS).schedule();
    }

    /** One fake votes on several sites in a row, on the server it is on, like a real voter would. */
    void startVoteSession(Config.Votes v) {
        long now = System.currentTimeMillis();
        List<Fake> pool = core.fakes.stream()
                .filter(f -> !f.afk() && !core.isAuth(f.server) && watched(f.server))
                .filter(f -> v.servers.contains("*") || v.servers.stream().anyMatch(x -> x.equalsIgnoreCase(f.server)))
                .filter(f -> now - core.history.lastVote(f.name) > v.cooldownHours * 3600000L)
                .collect(Collectors.toList());
        if (pool.isEmpty()) return;
        Fake f = pool.get(core.rnd(0, pool.size() - 1));
        core.history.voted(f.name);
        List<String> sites = new ArrayList<>(v.sites);
        Collections.shuffle(sites);
        int n = Math.min(sites.size(), Math.max(1, core.range(v.sitesPerSession)));
        int delay = 0;
        for (int i = 0; i < n; i++) {
            final String site = sites.get(i);
            final String reward = v.rewards.isEmpty() ? "" : v.rewards.get(core.rnd(0, v.rewards.size() - 1));
            core.proxy.getScheduler().buildTask(core, () -> { if (core.fakes.contains(f)) core.messaging.sendTo(f.server, "VOTE", f.name, site, reward); })
                    .delay(delay, TimeUnit.SECONDS).schedule();
            delay += core.range(v.gapSeconds);
        }
        core.dbg("fake vote session: %s on %s votes on %d site(s)", f.name, f.server, n);
    }

    // ---------------------------------------------------------------- /msg /r /tpa to fakes

    static final Set<String> MSG_CMDS = Set.of("msg", "tell", "w", "whisper", "m", "t", "pm", "dm", "message", "emsg", "etell", "ewhisper");
    static final Set<String> REPLY_CMDS = Set.of("r", "reply", "er", "ereply");
    static final Set<String> TPA_CMDS = Set.of("tpa", "tpahere", "tpask", "call", "etpa", "etpahere", "etpask", "ecall");
    final Map<UUID, String> lastMsg = new ConcurrentHashMap<>();

    @Subscribe(order = PostOrder.EARLY)
    public void onCommand(CommandExecuteEvent e) {
        if (!core.cfg.msg.enabled || !e.getResult().isAllowed() || !(e.getCommandSource() instanceof Player p)) return;
        String[] t = e.getCommand().trim().split("\\s+");
        if (t.length < 2) return;
        String cmd = t[0].toLowerCase();
        int colon = cmd.indexOf(':');
        if (colon >= 0) cmd = cmd.substring(colon + 1);
        String server = core.serverOf(p);
        if (server == null || core.isAuth(server) || core.tabList.unauthed.contains(p.getUniqueId())) return;
        String target, message = "";
        boolean tpa = TPA_CMDS.contains(cmd);
        if (MSG_CMDS.contains(cmd) && t.length >= 3) {
            target = t[1];
            message = String.join(" ", Arrays.copyOfRange(t, 2, t.length));
        } else if (REPLY_CMDS.contains(cmd)) {
            target = lastMsg.get(p.getUniqueId());
            if (target == null) return;
            message = String.join(" ", Arrays.copyOfRange(t, 1, t.length));
        } else if (tpa) {
            target = t[1];
        } else {
            return;
        }
        final String tn = target;
        Fake f = core.fakes.stream().filter(x -> x.name.equalsIgnoreCase(tn) && x.server.equalsIgnoreCase(server)).findFirst().orElse(null);
        if (f == null) return;
        e.setResult(CommandExecuteEvent.CommandResult.denied());
        if (tpa) handleTpa(p, f); else handleMsg(p, f, message);
    }

    void handleMsg(Player p, Fake f, String message) {
        lastMsg.put(p.getUniqueId(), f.name);
        p.sendMessage(whisper(core.cfg.msg.outgoing, "commands.message.display.outgoing", p.getUsername(), f.name, message, true));
        if (f.afk()) {
            p.sendMessage(LEGACY_HEX.deserialize(core.cfg.afk.msgNotice.replace("{TARGET}", f.name)));
            return;
        }
        if (core.rnd(1, 100) > core.cfg.msg.replyPercent) return;
        core.proxy.getScheduler().buildTask(core, () -> {
            if (!core.fakes.contains(f) || !p.isActive()) return;
            core.ai.reply(f, message, p.getUsername(), whisperReply(message, p.getUsername(), f.server), reply -> {
                p.sendMessage(whisper(core.cfg.msg.incoming, "commands.message.display.incoming", f.name, p.getUsername(), style(f, reply), false));
                lastMsg.put(p.getUniqueId(), f.name);
            });
        }).delay(core.range(core.cfg.msg.replyDelaySeconds), TimeUnit.SECONDS).schedule();
    }

    Component whisper(String fmt, String key, String sender, String target, String text, boolean outgoing) {
        if (fmt == null || fmt.isBlank()) {
            return Component.translatable(key, Component.text(outgoing ? target : sender), Component.text(text))
                    .color(NamedTextColor.GRAY).decorate(TextDecoration.ITALIC);
        }
        return LEGACY_HEX.deserialize(fmt.replace("{SENDER}", sender).replace("{TARGET}", target).replace("{MESSAGE}", "{MSG}"))
                .replaceText(r -> r.matchLiteral("{MSG}").replacement(Component.text(text)));
    }

    String whisperReply(String message, String player, String server) {
        String m = " " + message.toLowerCase().replaceAll("[^a-z0-9' ]", " ") + " ";
        for (Map.Entry<String, List<String>> r : rulesFor(server).entrySet()) {
            if (r.getKey().startsWith("@")) continue;
            for (String kw : r.getKey().split(",")) {
                String k = kw.trim();
                if (!k.isEmpty() && m.contains(" " + k + " ")) return pick(r.getValue()).replace("%player%", player);
            }
        }
        return pick(core.cfg.msg.replies).replace("%player%", player);
    }

    String pick(List<String> l) { return l.isEmpty() ? "" : l.get(core.rnd(0, l.size() - 1)); }

    void handleTpa(Player p, Fake f) {
        p.sendMessage(LEGACY_HEX.deserialize(core.cfg.msg.tpaSent.replace("{TARGET}", f.name)));
        if (!core.cfg.msg.tpaCancelHint.isBlank()) p.sendMessage(LEGACY_HEX.deserialize(core.cfg.msg.tpaCancelHint));
        boolean deny = core.rnd(1, 100) <= core.cfg.msg.tpaDenyPercent;
        int after = deny ? core.rnd(6, 25) : core.cfg.msg.tpaTimeoutSeconds;
        String text = deny ? core.cfg.msg.tpaDenied : core.cfg.msg.tpaTimeout;
        if (text == null || text.isBlank()) return;
        core.proxy.getScheduler().buildTask(core, () -> {
            if (p.isActive()) p.sendMessage(LEGACY_HEX.deserialize(text.replace("{TARGET}", f.name)));
        }).delay(after, TimeUnit.SECONDS).schedule();
    }

    void sayAs(Fake f, List<String> replies, String player, int[] delay) {
        if (replies.isEmpty()) return;
        String text = fresh(replies).replace("%player%", player);
        core.proxy.getScheduler().buildTask(core, () -> { if (core.fakes.contains(f)) core.ai.rephrase(f, text, t -> chat(f, t)); }).delay(Math.max(0, core.range(delay)), TimeUnit.SECONDS).schedule();
    }

    /** Real player died / got an advancement (reported by the bridge): a fake on that server may react. */
    long lastEventReact;

    void react(String kind, String player, String server, String extra) {
        Config.Chat cc = core.cfg.chat;
        boolean wanted = kind.equals("build") ? cc.reactToBuilds : kind.equals("milestone") ? cc.reactToMilestones : cc.reactToEvents;
        if (!cc.enabled || !wanted || core.paused || server == null || core.isAuth(server)) return;
        long now = System.currentTimeMillis();
        if (now - lastEventReact < 15000 || core.rnd(1, 100) > cc.reactEventPercent) return;
        lastEventReact = now;
        String key;
        List<String> def;
        if (kind.equals("death")) {
            key = "@death";
            def = List.of("f", "rip", "oof", "rip %player%", "lmao", "unlucky", "ouch");
        } else if (kind.equals("build")) {
            key = "@build";
            def = List.of("nice build %player%", "that looks sick", "wow %player% thats big", "build looks good", "gg %player%");
        } else if (kind.equals("milestone")) {
            key = "@milestone";
            def = List.of("%n% hours already, respect %player%", "gg %player%", "wow %n%h on here", "o7 %player%");
        } else {
            key = "@adv";
            def = List.of("gg", "nice", "gj %player%", "congrats %player%", "nice one", "ggs");
        }
        String n = extra == null ? "" : extra;
        List<String> rep = rulesFor(server).getOrDefault(key, def).stream().map(x -> x.replace("%n%", n)).collect(Collectors.toList());
        say(server, rep, player, cc.reactEventDelaySeconds);
    }
    // ---------------------------------------------------------------- fake-to-fake conversations

    private void converse(Fake from, String said, int turn) {
        Config.Chat c = core.cfg.chat;
        if (turn >= c.conversationMaxTurns || core.rnd(1, 100) > c.conversationPercent) return;
        List<Fake> others = fakes.stream().filter(f -> f != from && !f.afk() && f.server.equalsIgnoreCase(from.server)).collect(Collectors.toList());
        if (others.isEmpty()) return;
        Fake to = pickTalker(others);
        core.history.bond(from.name, to.name);
        String reply = convoReply(said, from.name, from.server);
        if (reply.isEmpty()) return;
        core.proxy.getScheduler().buildTask(core, () -> {
            if (core.paused || !c.enabled || to.afk() || !fakes.contains(to) || !to.server.equalsIgnoreCase(from.server)) return;
            core.ai.reply(to, said, from.name, reply, text -> {
                chat(to, text);
                converse(to, text, turn + 1);
            });
        }).delay(Math.max(1, core.range(c.conversationDelaySeconds)), TimeUnit.SECONDS).schedule();
    }

    /** A responses.txt keyword match, else the @question / @convo lines. */
    private String convoReply(String said, String name, String server) {
        Map<String, List<String>> rules = rulesFor(server);
        String m = " " + said.toLowerCase().replaceAll("[^a-z0-9' ]", " ") + " ";
        for (Map.Entry<String, List<String>> r : rules.entrySet()) {
            if (r.getKey().startsWith("@")) continue;
            for (String kw : r.getKey().split(",")) {
                if (!kw.isBlank() && m.contains(" " + kw.trim() + " ")) return pick(r.getValue()).replace("%player%", name);
            }
        }
        List<String> fallback = said.contains("?")
                ? rules.getOrDefault("@question", List.of("idk", "not sure", "maybe", "yeah i think so", "no idea"))
                : rules.getOrDefault("@convo", List.of("yeah", "same", "true", "lol", "nice", "fr"));
        return fresh(fallback).replace("%player%", name);
    }

    // ---------------------------------------------------------------- AFK

    void scheduleAfk() {
        core.proxy.getScheduler().buildTask(core, () -> {
            try {
                Config.Afk a = core.cfg.afk;
                if (a.enabled && !core.paused) {
                    List<Fake> active = fakes.stream().filter(f -> !f.afk()).collect(Collectors.toList());
                    if (!active.isEmpty() && (fakes.size() - active.size() + 1) * 100 <= fakes.size() * a.maxPercent) {
                        Fake f = active.get(core.rnd(0, active.size() - 1));
                        f.afkUntil = System.currentTimeMillis() + Math.max(1, core.range(a.durationSeconds)) * 1000L;
                        core.messaging.sendTo(f.server, "AFK", f.name, "1", "");
                    }
                }
            } finally { scheduleAfk(); }
        }).delay(Math.max(5, core.range(core.cfg.afk.everySeconds)), TimeUnit.SECONDS).schedule();
    }
}
