package xyz.nexoria.fakeplayers;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Messages the plugin itself sends (commands, errors). lang/en.properties is written on first start; set "lang" in
 * config.json to another code to use lang/<code>.properties (a copy of en is created to translate). Missing keys fall back to English.
 */
class Lang extends Module {
    static final Map<String, String> DEFAULTS = new LinkedHashMap<>();
    private final Map<String, String> msgs = new ConcurrentHashMap<>();

    static {
        d("fp.nopermission", "You don't have permission for that.");
        d("fp.paused", "Paused (no joins/leaves/chat).");
        d("fp.resumed", "Resumed.");
        d("fp.adding", "Adding {0}");
        d("fp.cantadd", "Can't add {0}: invalid name, or it is already online or joining.");
        d("fp.removed", "Removed {0}");
        d("fp.nosuchfake", "No such fake player.");
        d("fp.validate.ok", "config.json looks fine.");
        d("fp.validate.issues", "{0} issue(s) found in config.json:");
        d("glist.hint", "To view all players on servers, use /glist all.");
        d("glist.total.one", "There is 1 player connected to the proxy.");
        d("glist.total.many", "There are {0} players connected to the proxy.");
        d("server.nosuch", "Server {0} doesn't exist.");
        d("server.onlyplayers", "Only players can run this command.");
        d("server.already", "You are already connected to this server!");
        d("server.current", "You are currently connected to {0}.");
        d("server.unknown", "unknown");
        d("server.available", "Available servers: ");
        d("server.hover.here", "Currently connected to this server");
        d("server.hover.click", "Click to connect to this server");
        d("server.players.one", "{0} player online");
        d("server.players.many", "{0} players online");
        d("privacy.optout", "Done: your chat is no longer sent to AI. Run the command again to undo.");
        d("privacy.optin", "Your chat may be used for AI replies again.");
    }

    private static void d(String k, String v) { DEFAULTS.put(k, v); }

    Lang(FakePlayers core) { super(core); msgs.putAll(DEFAULTS); }

    void load() {
        msgs.clear();
        msgs.putAll(DEFAULTS);
        try {
            Path folder = dir.resolve("lang");
            Files.createDirectories(folder);
            Path en = folder.resolve("en.properties");
            if (!Files.exists(en)) {
                StringBuilder sb = new StringBuilder("# Messages. {0}, {1} are filled in by the plugin. Missing keys use the English text.\n");
                DEFAULTS.forEach((k, v) -> sb.append(k).append('=').append(v.replace("\\", "\\\\").replace("\n", "\\n")).append('\n'));
                Files.writeString(en, sb.toString(), StandardCharsets.UTF_8);
            }
            String code = core.cfg.lang == null ? "en" : core.cfg.lang.replaceAll("[^A-Za-z0-9_-]", "");
            if (code.isEmpty()) code = "en";
            Path f = folder.resolve(code + ".properties");
            if (!Files.exists(f)) Files.copy(en, f);
            if (!code.equals("en") || Files.exists(f)) {
                Properties p = new Properties();
                try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) { p.load(r); }
                for (String k : p.stringPropertyNames()) msgs.put(k, p.getProperty(k));
            }
        } catch (IOException e) {
            logger.warn("FakePlayers: could not load the language file: {}", e.toString());
        }
    }

    String get(String key, Object... args) {
        String s = msgs.getOrDefault(key, DEFAULTS.getOrDefault(key, key));
        for (int i = 0; i < args.length; i++) s = s.replace("{" + i + "}", String.valueOf(args[i]));
        return s;
    }
}
