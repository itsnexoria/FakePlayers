package xyz.nexoria.fakeplayers;

import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Messages from plugins/FakePlayersBridge/lang.yml; missing keys fall back to the copy inside the jar. */
class Lang {
    private final YamlConfiguration cfg;

    Lang(Bridge plugin) {
        File f = new File(plugin.getDataFolder(), "lang.yml");
        if (!f.exists()) plugin.saveResource("lang.yml", false);
        cfg = YamlConfiguration.loadConfiguration(f);
        try (java.io.InputStream raw = plugin.getResource("lang.yml")) {
            if (raw != null) cfg.setDefaults(YamlConfiguration.loadConfiguration(new InputStreamReader(raw, StandardCharsets.UTF_8)));
        } catch (IOException ignored) { }
    }

    String get(String key, Object... args) {
        String s = cfg.getString(key);
        if (s == null) s = key;
        for (int i = 0; i < args.length; i++) s = s.replace("{" + i + "}", String.valueOf(args[i]));
        return s;
    }
}
