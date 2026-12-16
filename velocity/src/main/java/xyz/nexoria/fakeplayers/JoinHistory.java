package xyz.nexoria.fakeplayers;

import com.google.gson.reflect.TypeToken;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/** Who has joined before, kept in history.json across restarts. */
class JoinHistory extends Module {
    static class Entry {
        long first, last, minutes;
        int joins;
        long lastVote;
        String rank, flag, personality, friend;
        Map<String, Integer> bonds; // fake name (lower) -> how often they chatted together
    }

    private final Map<String, Entry> seen = new ConcurrentHashMap<>();
    private volatile boolean dirty;

    JoinHistory(FakePlayers core) { super(core); }

    void load() {
        Path file = dir.resolve("history.json");
        if (!Files.exists(file)) return;
        try {
            Map<String, Entry> m = gson.fromJson(Files.readString(file), new TypeToken<Map<String, Entry>>() { }.getType());
            if (m != null) seen.putAll(m);
        } catch (Exception e) {
            logger.warn("could not read history.json: {}", e.toString());
        }
    }

    synchronized void save() {
        if (!dirty) return;
        dirty = false;
        try {
            Path tmp = dir.resolve("history.json.tmp");
            Files.writeString(tmp, gson.toJson(seen));
            Files.move(tmp, dir.resolve("history.json"), StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            dirty = true;
            logger.warn("could not save history.json: {}", e.toString());
        }
    }

    void joined(Fake f) {
        long now = System.currentTimeMillis();
        f.joinedAt = now;
        Entry e = seen.computeIfAbsent(f.name.toLowerCase(), k -> new Entry());
        if (e.first == 0) e.first = now;
        e.last = now;
        e.joins++;
        if (e.rank == null) { e.rank = f.rankName; e.flag = f.flag; e.personality = f.personality.name; }
        dirty = true;
    }

    void left(Fake f) {
        Entry e = seen.get(f.name.toLowerCase());
        if (e == null || f.joinedAt == 0) return;
        e.last = System.currentTimeMillis();
        e.minutes += (e.last - f.joinedAt) / 60000;
        dirty = true;
    }

    /** Narrows the names that may join now: mostly familiar ones, a few new ones per day. */
    List<String[]> candidates(List<String[]> pool) {
        Config.History h = core.cfg.history;
        if (!h.enabled || seen.size() < h.startNames) return pool;
        List<String[]> known = pool.stream().filter(n -> seen.containsKey(n[0].toLowerCase())).collect(Collectors.toList());
        List<String[]> fresh = pool.stream().filter(n -> !seen.containsKey(n[0].toLowerCase())).collect(Collectors.toList());
        if (known.isEmpty()) return fresh;
        ZoneId zone;
        try { zone = ZoneId.of(core.cfg.timezone); } catch (Exception e) { zone = ZoneId.systemDefault(); }
        long today = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli();
        boolean allowNew = !fresh.isEmpty() && seen.values().stream().filter(e -> e.first >= today).count() < h.newPerDay;
        return allowNew && core.rnd(1, 100) <= h.newChancePercent ? fresh : known;
    }

    long lastVote(String name) {
        Entry e = seen.get(name.toLowerCase());
        return e == null ? 0 : e.lastVote;
    }

    void voted(String name) {
        seen.computeIfPresent(name.toLowerCase(), (k, e) -> { e.lastVote = System.currentTimeMillis(); dirty = true; return e; });
    }

    /** Gives a returning name the look it had before; names.txt values and /fp edit still win. */
    void restoreIdentity(Fake f, String[] ne) {
        Entry e = seen.get(f.name.toLowerCase());
        if (!core.cfg.history.keepIdentity || e == null || e.rank == null) return;
        if (ne[1].isBlank()) {
            for (Config.Rank r : core.cfg.ranks) {
                if (!r.name.equalsIgnoreCase(e.rank)) continue;
                f.prefix = r.prefix; f.sortKey = r.sortKey; f.suffix = r.suffix == null ? "" : r.suffix; f.rankName = r.name;
            }
        }
        if (e.flag != null) f.flag = e.flag;
        if (ne[3].isBlank() && e.personality != null) f.personality = core.population.pickPersonality(e.personality);
    }

    /** The same friend every time, picked from the known names on first use. */
    String friendOf(String name, List<String[]> pool) {
        Entry e = seen.get(name.toLowerCase());
        if (e == null) return null;
        if (e.friend == null) {
            List<String> known = pool.stream().map(n -> n[0]).filter(n -> !n.equalsIgnoreCase(name) && seen.containsKey(n.toLowerCase())).collect(Collectors.toList());
            if (known.isEmpty()) return null;
            e.friend = known.get(core.rnd(0, known.size() - 1));
            Entry other = seen.get(e.friend.toLowerCase());
            if (other != null && other.friend == null) other.friend = name;
            dirty = true;
        }
        return e.friend;
    }

    String friendNamed(String name) {
        Entry e = seen.get(name.toLowerCase());
        return e == null ? null : e.friend;
    }
    /** Two fakes talked to each other; after a few times they become friends for good. */
    void bond(String a, String b) {
        Entry ea = seen.get(a.toLowerCase()), eb = seen.get(b.toLowerCase());
        if (ea == null || eb == null) return;
        bump(ea, b);
        bump(eb, a);
    }
    private synchronized void bump(Entry e, String other) {
        if (!(e.bonds instanceof ConcurrentHashMap)) {
            Map<String, Integer> old = e.bonds;
            e.bonds = new ConcurrentHashMap<>();
            if (old != null) e.bonds.putAll(old);
        }
        int n = e.bonds.merge(other.toLowerCase(), 1, Integer::sum);
        if (e.friend == null && n >= 5) e.friend = other;
        dirty = true;
    }
    /** Forgets rank, flag and personality (one name, or everyone when null), so they are rolled again. */
    void reroll(String name) {
        for (var e : seen.entrySet())
            if (name == null || e.getKey().equalsIgnoreCase(name)) { e.getValue().rank = e.getValue().flag = e.getValue().personality = null; dirty = true; }
    }

    String describe(String name) {
        Entry e = seen.get(name.toLowerCase());
        if (e == null) return "never joined";
        long days = (System.currentTimeMillis() - e.first) / 86_400_000L;
        return e.joins + " joins, " + e.minutes + " min played, first seen " + days + "d ago";
    }
}
