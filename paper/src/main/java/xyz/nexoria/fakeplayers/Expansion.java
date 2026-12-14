package xyz.nexoria.fakeplayers;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;

/**
 * %id_online% (real + fakes on this server), %id_fake_server%, %id_fake_total%,
 * %id_activity_<server>% and %id_activity_total% (real + fake players, network wide).
 * Registered once per identifier in the bridge config (placeholder-identifiers).
 */
public class Expansion extends PlaceholderExpansion {
    private final Bridge plugin;
    private final String id;

    public Expansion(Bridge plugin, String id) { this.plugin = plugin; this.id = id; }

    @Override public @NotNull String getIdentifier() { return id; }
    @Override public @NotNull String getAuthor() { return "Willem"; }
    @Override public @NotNull String getVersion() { return "3.4.0"; }
    @Override public boolean persist() { return true; }

    @Override
    public String onRequest(OfflinePlayer player, @NotNull String params) {
        String p = params.toLowerCase();
        if (p.equals("online")) return String.valueOf(Bukkit.getOnlinePlayers().size() + plugin.fakeHere);
        if (p.equals("fake_server")) return String.valueOf(plugin.fakeHere);
        if (p.equals("fake_total")) return String.valueOf(plugin.fakeTotal);
        if (p.equals("activity_total")) return String.valueOf(plugin.activityTotal);
        if (p.startsWith("activity_")) return String.valueOf(plugin.activity.getOrDefault(p.substring(9), 0));
        // bungee-style: %id_total% and %id_<server>% (what server-selector GUIs usually read)
        if (p.equals("total")) return String.valueOf(plugin.activityTotal);
        Integer v = plugin.activity.get(p);
        if (v != null) return String.valueOf(v);
        return id.equals("bungee") ? "0" : null;
    }
}
