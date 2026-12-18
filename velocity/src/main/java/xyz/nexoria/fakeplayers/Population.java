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

class Population extends Module {
    Population(FakePlayers core) { super(core); }

    volatile List<String[]> names = new CopyOnWriteArrayList<>();

    // ---------------------------------------------------------------- population logic

    double curveAt(double[] own) {
        Config c = core.cfg;
        ZoneId z;
        try { z = ZoneId.of(c.timezone); } catch (Exception ex) { z = ZoneId.systemDefault(); }
        ZonedDateTime t = ZonedDateTime.now(z);
        double h = t.getHour() + t.getMinute() / 60.0;
        int h0 = (int) h;
        double fr = h - h0;
        double[] cv = own != null && own.length == 24 ? own : c.curve != null && c.curve.length == 24 ? c.curve : new Config().curve;
        return cv[h0] + (cv[(h0 + 1) % 24] - cv[h0]) * fr;
    }

    int target() {
        Config c = core.cfg;
        int tg = (int) Math.round(c.min + (c.max - c.min) * curveAt(c.curve)) + core.noise - (int) Math.round(core.proxy.getPlayerCount() * c.reducePerRealPlayer);
        tg = Math.max(c.min / 2, Math.min(c.max, tg));
        if (c.serverProfiles == null || c.serverProfiles.isEmpty()) return tg;
        int profiled = 0, free = 0, all = 0;
        for (Map.Entry<String, Integer> s : c.servers.entrySet()) {
            if (s.getValue() <= 0 || core.isAuth(s.getKey()) || !available(s.getKey())) continue;
            all += s.getValue();
            int t = targetFor(s.getKey());
            if (t >= 0) profiled += t; else free += s.getValue();
        }
        return all == 0 ? tg : profiled + (int) Math.round(tg * (free / (double) all));
    }

    Config.ServerProfile profile(String server) {
        if (core.cfg.serverProfiles == null) return null;
        for (Map.Entry<String, Config.ServerProfile> e : core.cfg.serverProfiles.entrySet())
            if (e.getKey().equalsIgnoreCase(server) && e.getValue() != null) return e.getValue();
        return null;
    }

    /** Wanted fakes on one server from its own profile, or -1 when it has none. */
    int targetFor(String server) {
        Config.ServerProfile p = profile(server);
        if (p == null) return -1;
        Config c = core.cfg;
        int mn = p.min >= 0 ? p.min : c.min, mx = p.max >= 0 ? p.max : c.max;
        if (mx < mn) mx = mn;
        return (int) Math.round(mn + (mx - mn) * curveAt(p.curve));
    }

    int countOn(String server) {
        return (int) core.fakes.stream().filter(f -> !f.leaving && f.server.equalsIgnoreCase(server)).count();
    }

    void tick() {
        if (core.paused) return;
        if (core.rnd(1, 100) <= 3) core.noise = core.rnd(-2, 2);
        long now = System.currentTimeMillis();
        for (Fake f : fakes) {
            if (f.afk() && now >= f.afkUntil) {
                f.afkUntil = 0;
                core.messaging.sendTo(f.server, "AFK", f.name, "0", "");
            }
        }
        int size = core.fakes.size() + core.pending.size();
        int target = Math.min(target(), names.size());

        for (Fake f : core.fakes) {
            if (now >= f.leaveAt && size > core.cfg.min && !f.leaving) { leave(f); return; }
        }
        if (size < target && core.rnd(1, 100) <= 60) { addFake(null, false); return; }
        List<Fake> snapshot = new ArrayList<>(core.fakes);
        if (core.cfg.serverProfiles != null && !core.cfg.serverProfiles.isEmpty() && core.rnd(1, 100) <= 40) {
            for (Fake f : snapshot) {
                int t = targetFor(f.server);
                if (t >= 0 && !f.leaving && countOn(f.server) > t + 1) { leave(f); return; } // server is over its own target
            }
        }
        if (size > target && core.rnd(1, 100) <= 50 && !snapshot.isEmpty()) { removeFake(snapshot.get(core.rnd(0, snapshot.size() - 1))); return; }
        for (Fake f : core.fakes) {
            if (now >= f.nextMove && !f.afk() && !f.leaving) {
                f.nextMove = now + core.range(core.cfg.moveEverySeconds) * 1000L;
                if (core.rnd(1, 100) <= core.cfg.movePercent) move(f);
                return;
            }
        }
    }

    /** False when the name can't join (invalid, already online or nothing to pick). */
    boolean addFake(String forced, boolean silent) {
        Set<String> used = new HashSet<>();
        for (Fake f : core.fakes) used.add(f.name.toLowerCase());
        used.addAll(core.pending);
        for (Player p : core.proxy.getAllPlayers()) used.add(p.getUsername().toLowerCase());

        String[] pick = null;
        if (forced != null) {
            if (!forced.matches("[A-Za-z0-9_]{1,16}")) return false; // longer/odd names break client tab packets
            if (used.contains(forced.toLowerCase())) return false;
            for (String[] n : names) if (n[0].equalsIgnoreCase(forced)) pick = n;
            if (pick == null) pick = new String[]{forced, "", forced, ""};
        } else {
            List<String[]> pool = names.stream().filter(n -> !used.contains(n[0].toLowerCase())).collect(Collectors.toList());
            if (pool.isEmpty()) return false;
            pick = pickWeighted(core.history.candidates(pool));
            if (pick == null) pick = pickWeighted(pool);
            if (pick == null) return false;
        }
        final String[] ne = pick;
        final String key = ne[0].toLowerCase();
        core.pending.add(key);

        core.skins.get(skinFor(ne))
                .thenCompose(p -> {
                    List<String> fb = core.cfg.skinFallbackPool;
                    if (p.isEmpty() && fb != null && !fb.isEmpty()) return core.skins.get(fb.get(core.rnd(0, fb.size() - 1)));
                    return CompletableFuture.completedFuture(p);
                })
                .orTimeout(180, TimeUnit.SECONDS) // lookups are queued; 30s gave later fakes default skins
                .exceptionally(t -> List.of())
                .thenAccept(props -> {
                    core.pending.remove(key);
                    if (core.proxy.getPlayer(ne[0]).isPresent()) return; // a real player took the name during the lookup
                    core.dbg("skin %s: %s", ne[0], props.isEmpty() ? "none found (default/fallback skin)" : "ok");
                    UUID id = UUID.nameUUIDFromBytes(("OfflinePlayer:" + ne[0]).getBytes(StandardCharsets.UTF_8));
                    String server = overrideServer(ne[0]);
                    if (server == null) { core.logger.warn("FakePlayers: no usable server for {} - check that the servers in config.json exist in velocity.toml", ne[0]); return; }
                    Config.Rank rk = rankFor(ne[1]);
                    Fake f = new Fake(id, ne[0], rk.prefix, rk.sortKey, pickPersonality(ne[3]), server);
                    f.profile = new GameProfile(id, ne[0], props);
                    f.suffix = rk.suffix == null ? "" : rk.suffix;
                    f.rankName = rk.name;
                    f.flag = core.tabList.pickFlag();
                    core.history.restoreIdentity(f, ne);
                    core.editor.applyOverrides(f);
                    f.latency = core.range(core.cfg.latency);
                    long now = System.currentTimeMillis();
                    f.leaveAt = now + (silent ? core.rnd(1, Math.max(1, core.range(core.cfg.stayMinutes))) : core.range(core.cfg.stayMinutes)) * 60000L;
                    if (isRegular(f.name)) { long end = windowEnd(f.name, now); if (end > 0) f.leaveAt = end + core.rnd(-5, 10) * 60000L; }
                    f.nextMove = now + core.range(core.cfg.moveEverySeconds) * 1000L;
                    core.fakes.add(f);
                    core.history.joined(f);
                    core.dbg("fake joined: %s on %s rank=%s personality=%s silent=%s (now %d fakes)", f.name, server, rk.name, f.personality.name, silent, core.fakes.size());
                    for (Player p : core.proxy.getAllPlayers()) core.tabList.addEntry(p, f);
                    if (!silent) core.messaging.sendTo(server, "JOIN", f.name, "", "");
                    if (!silent) greetOrBringFriend(f, forced == null);
                    core.messaging.broadcastState();
                })
                .exceptionally(t -> {
                    core.pending.remove(key);
                    core.logger.warn("FakePlayers: could not add {}", ne[0], t);
                    return null;
                });
        return true;
    }

    /** A normal session end: sometimes says bye first. */
    private void leave(Fake f) {
        Config.Chat c = core.cfg.chat;
        if (!c.enabled || f.afk() || !core.chat.watched(f.server) || core.rnd(1, 100) > c.byePercent) { removeFake(f); return; }
        f.leaving = true;
        List<String> lines = core.chat.rulesFor(f.server).getOrDefault("@bye", List.of("gtg", "cya", "bye guys", "gn", "brb dinner"));
        core.chat.sayAs(f, lines, "", new int[]{0, 0});
        core.proxy.getScheduler().buildTask(core, () -> removeFake(f)).delay(core.rnd(5, 10), TimeUnit.SECONDS).schedule();
    }

    private void greetOrBringFriend(Fake f, boolean mayBringFriend) {
        Config.Chat c = core.cfg.chat;
        String bud = core.history.friendNamed(f.name);
        if (bud != null && c.enabled && core.chat.watched(f.server) && core.rnd(1, 100) <= c.friendGreetPercent) {
            for (Fake o : core.fakes)
                if (o != f && !o.afk() && o.name.equalsIgnoreCase(bud) && o.server.equalsIgnoreCase(f.server)) {
                    core.chat.sayAs(f, List.of("yo %player%", "%player% !!", "hey %player%", "oh %player% ur here"), o.name, new int[]{6, 16});
                    break;
                }
        }
        if (c.enabled && core.rnd(1, 100) <= c.helloPercent && core.chat.watched(f.server)) {
            List<String> lines = core.chat.rulesFor(f.server).getOrDefault("@hello", List.of("hi", "hey", "yo", "hello", "heyy"));
            core.chat.sayAs(f, lines, "", new int[]{4, 12});
        }
        if (!mayBringFriend || core.rnd(1, 100) > core.cfg.history.friendPercent) return;
        String friend = core.history.friendOf(f.name, names);
        if (friend == null) return;
        core.proxy.getScheduler().buildTask(core, () -> {
            if (core.paused || !core.fakes.contains(f) || core.fakes.size() + core.pending.size() >= core.cfg.max) return;
            pinned.put(friend.toLowerCase(), f.server);
            if (!addFake(friend, false)) pinned.remove(friend.toLowerCase());
        }).delay(core.rnd(15, 60), TimeUnit.SECONDS).schedule();
    }

    void removeFake(Fake f) {
        if (!core.fakes.remove(f)) return;
        core.history.left(f);
        core.dbg("fake left: %s from %s (now %d fakes)", f.name, f.server, core.fakes.size());
        for (Player p : core.proxy.getAllPlayers()) p.getTabList().removeEntry(f.id);
        core.messaging.sendTo(f.server, "LEAVE", f.name, "", "");
        core.messaging.broadcastState();
    }

    void move(Fake f) {
        String old = f.server;
        String next = pickServer();
        if (next == null || next.equals(old) || core.editor.ov(f.name, "server") != null) return; // /fp edit server pins it
        core.dbg("fake moved: %s %s -> %s", f.name, old, next);
        core.messaging.sendTo(old, "LEAVE", f.name, "", "");
        core.proxy.getScheduler().buildTask(core, () -> {
            if (!core.fakes.contains(f)) return; // left while switching
            f.server = next;
            core.messaging.sendTo(next, "JOIN", f.name, "", "");
            for (Player p : core.proxy.getAllPlayers()) core.tabList.sync(p); // tab entry leaves the old server's viewers and appears for the new one's
        }).delay(core.rnd(1, 3), TimeUnit.SECONDS).schedule();
    }

    String pickServer() { return pickServer(false); }

    String pickServer(boolean ignoreCaps) {
        List<String> ok = new ArrayList<>();
        List<Integer> w = new ArrayList<>();
        int total = 0;
        for (Map.Entry<String, Integer> s : core.cfg.servers.entrySet()) {
            if (core.proxy.getServer(s.getKey()).isPresent() && s.getValue() > 0 && !core.isAuth(s.getKey()) && available(s.getKey())
                    && (ignoreCaps || targetFor(s.getKey()) < 0 || countOn(s.getKey()) < targetFor(s.getKey()))) { ok.add(s.getKey()); w.add(s.getValue()); total += s.getValue(); }
        }
        if (ok.isEmpty()) return null;
        int r = core.rnd(1, total), acc = 0;
        for (int i = 0; i < ok.size(); i++) { acc += w.get(i); if (r <= acc) return ok.get(i); }
        return ok.get(0);
    }

    /** Fakes leave and rejoin as if the server restarted. */
    void restartWave(String sn) {
        boolean added = restarting.add(sn.toLowerCase()); // keep new fakes off it meanwhile
        serverWentDown(sn);
        core.proxy.getScheduler().buildTask(core, () -> {
            if (added) restarting.remove(sn.toLowerCase());
            serverBackUp(sn);
        }).delay(core.cfg.restarts.simulateSeconds, TimeUnit.SECONDS).schedule();
    }

    boolean available(String server) {
        return !maintenance.contains(server.toLowerCase()) && !restarting.contains(server.toLowerCase()) && serverDown.stream().noneMatch(server::equalsIgnoreCase);
    }

    Config.Rank pickRank() {
        int total = 0;
        for (Config.Rank r : core.cfg.ranks) total += Math.max(0, r.weight);
        if (core.cfg.ranks.isEmpty() || total <= 0) return new Config.Rank();
        int x = core.rnd(1, total), acc = 0;
        for (Config.Rank r : core.cfg.ranks) { acc += Math.max(0, r.weight); if (x <= acc) return r; }
        return core.cfg.ranks.get(0);
    }

    /** Rank by name; unknown text is treated as a raw prefix; empty = random weighted rank. */
    Config.Rank rankFor(String s) {
        if (s == null || s.isBlank()) return pickRank();
        for (Config.Rank r : core.cfg.ranks) if (r.name.equalsIgnoreCase(s.trim())) return r;
        Config.Rank last = core.cfg.ranks.isEmpty() ? new Config.Rank() : core.cfg.ranks.get(core.cfg.ranks.size() - 1);
        return new Config.Rank(s, s, last.sortKey, 1);
    }

    Config.Personality pickPersonality(String forced) {
        if (core.cfg.personalities.isEmpty()) return new Config.Personality();
        if (forced != null && !forced.isBlank())
            for (Config.Personality p : core.cfg.personalities) if (p.name.equalsIgnoreCase(forced.trim())) return p;
        int total = 0;
        for (Config.Personality p : core.cfg.personalities) total += Math.max(0, p.weight);
        if (total <= 0) return core.cfg.personalities.get(0);
        int x = core.rnd(1, total), acc = 0;
        for (Config.Personality p : core.cfg.personalities) { acc += Math.max(0, p.weight); if (x <= acc) return p; }
        return core.cfg.personalities.get(0);
    }

    String skinFor(String[] ne) {
        String o = core.editor.ov(ne[0], "skin");
        if (o != null) return o;
        return ne[2].isEmpty() ? ne[0] : ne[2];
    }

    String overrideServer(String name) {
        String pin = pinned.remove(name.toLowerCase());
        if (pin != null && core.proxy.getServer(pin).isPresent() && available(pin)) return pin;
        String o = core.editor.ov(name, "server");
        if (o != null) {
            Optional<RegisteredServer> rs = core.proxy.getServer(o);
            if (rs.isPresent() && !core.isAuth(o) && available(o)) return rs.get().getServerInfo().getName();
        }
        String any = pickServer();
        return any != null ? any : pickServer(true);
    }

    // ---------------------------------------------------------------- regulars (fixed daily windows)

    boolean isRegular(String name) {
        return core.cfg.regulars.enabled && Math.floorMod(name.toLowerCase().hashCode() * 31 + 7, 100) < core.cfg.regulars.percent;
    }

    /** End (epoch ms) of the window the name is in right now, or 0 when it is outside its daily window. */
    long windowEnd(String name, long now) {
        ZoneId z;
        try { z = ZoneId.of(core.cfg.timezone); } catch (Exception ex) { z = ZoneId.systemDefault(); }
        int h = name.toLowerCase().hashCode();
        double[] cv = core.cfg.curve != null && core.cfg.curve.length == 24 ? core.cfg.curve : new Config().curve;
        double sum = 0;
        for (double v : cv) sum += v;
        double x = Math.floorMod(h, 10000) / 10000.0 * sum, acc = 0;
        int base = 20;
        for (int i = 0; i < 24; i++) { acc += cv[i]; if (x <= acc) { base = i; break; } }
        int span = Math.max(1, core.cfg.regulars.hoursMax - core.cfg.regulars.hoursMin + 1);
        int hours = core.cfg.regulars.hoursMin + Math.floorMod(h >> 8, span);
        ZonedDateTime today = ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), z).truncatedTo(ChronoUnit.DAYS);
        for (int d = -1; d <= 0; d++) {
            ZonedDateTime day = today.plusDays(d);
            int drift = Math.floorMod(h * 31 + day.getDayOfYear() * 17, 61) - 30; // -30..+30 minutes, differs per day
            ZonedDateTime start = day.plusHours(base).plusMinutes(drift);
            ZonedDateTime end = start.plusHours(hours);
            if (now >= start.toInstant().toEpochMilli() && now < end.toInstant().toEpochMilli()) return end.toInstant().toEpochMilli();
        }
        return 0;
    }

    String[] pickWeighted(List<String[]> pool) {
        long now = System.currentTimeMillis();
        int[] w = new int[pool.size()];
        int total = 0;
        for (int i = 0; i < pool.size(); i++) {
            String n = pool.get(i)[0];
            w[i] = !isRegular(n) ? 1 : (windowEnd(n, now) > 0 ? 5 : 0);
            total += w[i];
        }
        if (total == 0) return null;
        int x = core.rnd(1, total), acc = 0;
        for (int i = 0; i < pool.size(); i++) { acc += w[i]; if (x <= acc) return pool.get(i); }
        return pool.get(0);
    }

    // ---------------------------------------------------------------- restarts and maintenance

    final Map<String, Integer> serverFails = new ConcurrentHashMap<>();
    final Set<String> serverDown = ConcurrentHashMap.newKeySet();
    final Map<String, String> rejoin = new ConcurrentHashMap<>();   // fake name -> server it was on
    final Map<String, String> pinned = new ConcurrentHashMap<>();   // fake name (lower) -> server it rejoins on
    final Set<String> maintenance = ConcurrentHashMap.newKeySet();   // set by /fp maintenance, kept in maintenance.json
    final Set<String> restarting = ConcurrentHashMap.newKeySet();    // simulated restarts, never saved

    synchronized void saveMaintenance() {
        try {
            Path tmp = dir.resolve("maintenance.json.tmp");
            Files.writeString(tmp, gson.toJson(new ArrayList<>(maintenance)));
            Files.move(tmp, dir.resolve("maintenance.json"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            logger.warn("could not save maintenance.json: {}", e.toString());
        }
    }

    void loadMaintenance() {
        try {
            Path f = dir.resolve("maintenance.json");
            if (!Files.exists(f)) return;
            List<String> l = gson.fromJson(Files.readString(f), new TypeToken<List<String>>() { }.getType());
            if (l != null) for (String s : l) maintenance.add(s.toLowerCase());
        } catch (Exception e) {
            logger.warn("could not read maintenance.json: {}", e.toString());
        }
    }

    void checkServers() {
        if (!core.cfg.restarts.autoDetect || core.paused) return;
        for (RegisteredServer s : core.proxy.getAllServers()) {
            String name = s.getServerInfo().getName();
            if (core.isAuth(name)) continue;
            s.ping().orTimeout(4, TimeUnit.SECONDS).whenComplete((ping, err) -> {
                if (err == null) {
                    serverFails.put(name, 0);
                    if (serverDown.remove(name)) serverBackUp(name);
                } else if (serverFails.merge(name, 1, Integer::sum) == 2 && serverDown.add(name)) {
                    serverWentDown(name);
                }
            });
        }
    }

    void serverWentDown(String name) {
        core.dbg("server %s looks down: its fakes leave in a wave", name);
        for (Fake f : new ArrayList<>(core.fakes)) {
            if (!f.server.equalsIgnoreCase(name)) continue;
            rejoin.put(f.name, name);
            core.proxy.getScheduler().buildTask(core, () -> { if (rejoin.containsKey(f.name)) removeFake(f); }).delay(core.range(core.cfg.restarts.leaveWaveSeconds), TimeUnit.SECONDS).schedule();
        }
    }

    void serverBackUp(String name) {
        List<String> back = new ArrayList<>();
        rejoin.forEach((fake, srv) -> { if (srv.equalsIgnoreCase(name)) back.add(fake); });
        core.dbg("server %s is back: %d fakes rejoin in a wave", name, back.size());
        for (String fake : back) {
            rejoin.remove(fake);
            if (core.fakes.stream().anyMatch(f -> f.name.equalsIgnoreCase(fake))) continue; // never left
            pinned.put(fake.toLowerCase(), name);
            core.proxy.getScheduler().buildTask(core, () -> { if (!addFake(fake, false)) pinned.remove(fake.toLowerCase()); }).delay(core.range(core.cfg.restarts.rejoinWaveSeconds), TimeUnit.SECONDS).schedule();
        }
    }}
