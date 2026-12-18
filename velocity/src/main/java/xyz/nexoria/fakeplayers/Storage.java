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

class Storage extends Module {
    Storage(FakePlayers core) { super(core); }


    /** Rewrites config.json when settings are missing (or obsolete), keeping the user's values. */
    private void upgrade(Path file, Config c) throws java.io.IOException {
        String merged = core.gson.toJson(c);
        String old = Files.readString(file);
        if (JsonParser.parseString(old).equals(JsonParser.parseString(merged))) return;
        unknown("", JsonParser.parseString(old), JsonParser.parseString(merged));
        Files.writeString(file.resolveSibling("config.json.bak"), old);
        Files.writeString(file, merged);
        core.logger.info("config.json updated to the new format (old one saved as config.json.bak)");
    }

    volatile List<String> warnings = new ArrayList<>();

    private void unknown(String path, com.google.gson.JsonElement old, com.google.gson.JsonElement now) {
        if (!old.isJsonObject() || !now.isJsonObject()) return;
        for (var e : old.getAsJsonObject().entrySet()) {
            if (e.getValue().isJsonNull()) continue;
            var other = now.getAsJsonObject().get(e.getKey());
            if (other == null) warnings.add("unknown setting '" + path + e.getKey() + "' was removed (typo? see config.json.bak)");
            else unknown(path + e.getKey() + ".", e.getValue(), other);
        }
    }

    /** Replaces unusable values in one config section with the defaults and says so. */
    private void check(String path, Object section, Object def) throws ReflectiveOperationException {
        for (var f : section.getClass().getFields()) {
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
            Object v = f.get(section), d = f.get(def);
            String name = path + f.getName();
            if (v == null) {
                f.set(section, d);
                warnings.add(name + " is null, using the default");
            } else if (v instanceof int[] r && (r.length != 2 || r[0] < 0 || r[0] > r[1])) {
                f.set(section, d);
                warnings.add(name + " must be [min, max], using the default");
            } else if (v instanceof Integer i && f.getName().endsWith("Percent") && (i < 0 || i > 100)) {
                f.set(section, d);
                warnings.add(name + " must be 0-100, using the default");
            } else if (f.getType().getEnclosingClass() == Config.class) {
                check(name + ".", v, d);
            }
        }
    }

    private void validate(Config c) throws ReflectiveOperationException {
        check("", c, new Config());
        if (c.min < 0 || c.min > c.max) warnings.add("min should be between 0 and max");
        if (c.curve.length != 24) warnings.add("curve needs 24 numbers, the default curve is used");
        if (c.tickSeconds < 1) { c.tickSeconds = 6; warnings.add("tickSeconds must be at least 1, using 6"); }
        try { c.ranks.removeIf(r -> r == null || r.name == null); } catch (UnsupportedOperationException ignored) { }
        if (c.ranks.isEmpty()) warnings.add("ranks is empty");
        try { java.time.ZoneId.of(c.timezone); } catch (Exception e) { warnings.add("unknown timezone '" + c.timezone + "', using the system one"); }
        for (String s : c.servers.keySet()) if (core.proxy.getServer(s).isEmpty()) warnings.add("servers: '" + s + "' is not a Velocity server");
        extra(c);
    }

    /** Checks beyond types and ranges: things that parse fine but would not work. */
    private void extra(Config c) {
        for (int i = 0; i < c.curve.length; i++)
            if (c.curve[i] < 0 || c.curve[i] > 1) { warnings.add("curve[" + i + "] should be between 0 and 1"); break; }
        for (Config.Rank r : c.ranks) {
            try { Integer.parseInt(r.sortKey.trim()); }
            catch (RuntimeException e) { warnings.add("rank '" + r.name + "': sortKey '" + r.sortKey + "' is not a number (tab order falls back to 0)"); }
            if (r.weight < 0) warnings.add("rank '" + r.name + "': weight is negative, treated as 0");
            if (c.luckperms.enabled && r.lpGroup != null && !r.lpGroup.isBlank() && r.lpGroup.contains(" ")) warnings.add("rank '" + r.name + "': lpGroup has a space");
        }
        for (String a : c.authServers) if (c.servers.containsKey(a)) warnings.add("servers: '" + a + "' is also in authServers, fakes are never placed there");
        if (c.servers.values().stream().noneMatch(w -> w > 0)) warnings.add("servers: no server has a weight above 0, fakes cannot join anywhere");
        for (var e : c.serverProfiles.entrySet()) {
            Config.ServerProfile p = e.getValue();
            if (p == null) { warnings.add("serverProfiles." + e.getKey() + " is empty"); continue; }
            if (core.proxy.getServer(e.getKey()).isEmpty()) warnings.add("serverProfiles: '" + e.getKey() + "' is not a Velocity server");
            if (p.min >= 0 && p.max >= 0 && p.min > p.max) warnings.add("serverProfiles." + e.getKey() + ": min is above max");
            if (p.curve != null && p.curve.length != 24) warnings.add("serverProfiles." + e.getKey() + ": curve needs 24 numbers, the global curve is used");
        }
        if (c.events.enabled) for (String s : c.events.servers) if (core.proxy.getServer(s).isEmpty()) warnings.add("events.servers: '" + s + "' is not a Velocity server");
        if (c.votes.enabled) for (String s : c.votes.servers) if (!s.equals("*") && core.proxy.getServer(s).isEmpty()) warnings.add("votes.servers: '" + s + "' is not a Velocity server");
        if (c.ai.enabled && c.ai.apiKey.isBlank() && c.ai.providers.stream().noneMatch(p -> p != null && p.apiKey != null && !p.apiKey.isBlank()))
            warnings.add("ai.enabled is on but no provider has an apiKey, scripted lines are used");
        if (c.discord.enabled && c.discord.botToken.isBlank()) warnings.add("discord.enabled is on but botToken is empty");
        if (c.luckperms.enabled && c.ranks.stream().noneMatch(r -> r.lpGroup != null && !r.lpGroup.isBlank()))
            warnings.add("luckperms.enabled is on but no rank sets lpGroup");
    }

    /** /fp validate: checks config.json as it is on disk without applying it. */
    List<String> audit() {
        List<String> saved = warnings;
        warnings = new ArrayList<>();
        try {
            String raw = Files.readString(core.dir.resolve("config.json"));
            Config c;
            try { c = core.gson.fromJson(raw, Config.class); }
            catch (com.google.gson.JsonParseException e) { return List.of("config.json is not valid JSON: " + e.getMessage()); }
            if (c == null) return List.of("config.json is empty");
            unknown("", JsonParser.parseString(raw), JsonParser.parseString(core.gson.toJson(c)));
            validate(c);
            if (core.population.names.size() < c.max) warnings.add("names pool (" + core.population.names.size() + ") is smaller than max (" + c.max + ")");
            return warnings;
        } catch (Exception e) {
            return List.of("could not check config.json: " + e);
        } finally {
            warnings = saved;
        }
    }

    void load() {
        warnings = new ArrayList<>();
        try {
            Files.createDirectories(core.dir);
            Path cf = core.dir.resolve("config.json");
            if (!Files.exists(cf)) Files.writeString(cf, core.gson.toJson(new Config()));
            Config c = core.gson.fromJson(Files.readString(cf), Config.class);
            if (c != null) {
                core.cfg = c;
                c.addPresets();
                upgrade(cf, c);
                validate(c);
            }

            List<String[]> newNames = new ArrayList<>();
            Path nf = core.dir.resolve("names.txt");
            if (!Files.exists(nf)) Files.writeString(nf, String.join("\n",
                    "# Name;rank(optional, rank name from config.json);skin(optional);personality(optional)",
                    "Kyle_88", "xXDarkXx", "Skyler", "MiningMike", "BuildBoss", "CreeperSlayer", "Nova_Star", "PixelPete",
                    "TheRealZed", "LunaWolf", "IronJake", "EmberFox", "CaptainCube", "RedstoneRay", "FrostByte", "AquaMan22",
                    "BlazeRunner", "QuietStorm", "VoidWalker", "HoneyBee_", "TNT_Tim", "SteveFan", "MaxPower", "EnderEli",
                    "GoldDigger", "CoolCat77", "NightOwl", "SwiftArrow", "ZoeBuilds", "DiamondDan", ""));
            for (String l : Files.readAllLines(nf)) {
                if (l.isBlank() || l.startsWith("#")) continue;
                String[] p = l.split(";", -1);
                String n = p[0].trim();
                if (!n.matches("[A-Za-z0-9_]{1,16}")) continue;
                newNames.add(new String[]{n, p.length > 1 ? p[1].trim() : "", p.length > 2 ? p[2].trim() : "", p.length > 3 ? p[3].trim() : ""});
            }

            if (core.cfg.names.generate) {
                Path gf = core.dir.resolve("generated.txt");
                List<String> lines = Files.exists(gf) ? Files.readAllLines(gf) : new ArrayList<>();
                Set<String> have = new HashSet<>();
                for (String[] n : newNames) have.add(n[0].toLowerCase());
                List<String> valid = new ArrayList<>();
                for (String l : lines) {
                    if (l.isBlank() || l.startsWith("#")) continue;
                    String[] p = l.split(";", -1);
                    String n = p[0].trim();
                    if (!n.matches("[A-Za-z0-9_]{1,16}") || !have.add(n.toLowerCase())) continue;
                    newNames.add(new String[]{n, p.length > 1 ? p[1].trim() : "", p.length > 2 ? p[2].trim() : "", p.length > 3 ? p[3].trim() : ""});
                    valid.add(l);
                }
                boolean changed = !Files.exists(gf);
                int guard = 0;
                while (valid.size() < core.cfg.names.poolSize && guard++ < 5000) {
                    String n = NameGen.generate();
                    if (!have.add(n.toLowerCase())) continue;
                    String rank = core.population.pickRank().name, pers = core.population.pickPersonality("").name;
                    newNames.add(new String[]{n, rank, "", pers});
                    valid.add(n + ";" + rank + ";;" + pers);
                    changed = true;
                }
                if (changed) Files.writeString(gf, "# auto-generated regulars, edit or delete freely (Name;rank;skin;personality)\n" + String.join("\n", valid) + "\n");
            }

            core.population.names = new CopyOnWriteArrayList<>(newNames);

            core.editor.overrides.clear();
            Path of = core.dir.resolve("overrides.json");
            if (Files.exists(of)) {
                Map<String, Map<String, String>> m = core.gson.fromJson(Files.readString(of), new TypeToken<Map<String, Map<String, String>>>() { }.getType());
                if (m != null) for (Map.Entry<String, Map<String, String>> e : m.entrySet()) core.editor.overrides.put(e.getKey().toLowerCase(), new ConcurrentHashMap<>(e.getValue()));
            }

            core.chat.chatLines.clear();
            Path chf = core.dir.resolve("chat.txt");
            if (!Files.exists(chf)) Files.writeString(chf, String.join("\n",
                    "# line, or server|line for a specific server",
                    "hey", "anyone on?", "gg", "lol", "brb", "nice build", "who wants to trade", "this server is actually fun",
                    "skyblock|anyone selling cobble gens?", "skyblock|need help with my island",
                    "smp|anyone know where spawn is from here", "smp|looking for a base partner",
                    "vanilla|just found diamonds", "vanilla|any1 wanna explore the nether", "lobby|how do i get to skyblock", ""));
            for (String l : Files.readAllLines(chf)) {
                if (l.isBlank() || l.startsWith("#")) continue;
                int i = l.indexOf('|');
                if (i > 0 && l.substring(0, i).matches("[a-zA-Z0-9_-]+")) core.chat.chatLines.add(new String[]{l.substring(0, i), l.substring(i + 1)});
                else core.chat.chatLines.add(new String[]{"", l});
            }

            Map<String, List<String>> loaded = new LinkedHashMap<>();
            Path rf = core.dir.resolve("responses.txt");
            if (!Files.exists(rf)) Files.writeString(rf, String.join("\n",
                    "# keyword1,keyword2 = reply1 | reply2   (use %player% for the player's name; @join greeting, @welcome first-time players; server:key=... for one server)",
                    "@join=welcome %player%|hey %player% o/|hi %player%|yo %player%",
                    "hi,hello,hey,sup,yo,hii=hey %player%|hi!|yo|sup %player%",
                    "help=try /help or ask staff|what do u need help with?",
                    "gg,ggs=gg|ggs",
                    "lol,lmao,haha=lol|lmao|haha",
                    "anyone=im here|whats up?",
                    "trade,selling,buying=how much?|what u selling",
                    "bye,cya,gtg=cya|bye|later",
                    "thanks,thx,ty=np|no problem|anytime", ""));
            for (String l : Files.readAllLines(rf)) {
                if (l.isBlank() || l.startsWith("#")) continue;
                int i = l.indexOf('=');
                if (i <= 0) { warnings.add("responses.txt: line without '=' ignored: " + l); continue; }
                List<String> rep = new ArrayList<>();
                for (String r : l.substring(i + 1).split("\\|")) if (!r.isBlank()) rep.add(r.trim());
                loaded.put(l.substring(0, i).trim().toLowerCase(), rep);
            }
            core.chat.rules = loaded;
            core.lang.load();
            for (String w : warnings) core.logger.warn("FakePlayers config: {}", w);
        } catch (Exception ex) {
            warnings.add("loading failed, previous settings kept where possible: " + ex.getMessage());
            core.logger.error("Config error", ex);
        }
    }}
