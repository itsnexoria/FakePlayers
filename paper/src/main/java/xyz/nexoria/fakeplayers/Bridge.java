package xyz.nexoria.fakeplayers;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import org.jetbrains.annotations.NotNull;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public class Bridge extends JavaPlugin implements PluginMessageListener, Listener {
    private static final String CHANNEL = "fakeplayers:main";
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder().character('&').hexColors().build();
    private boolean joinLeave, chat, events, sortTeams, listCommand, debug;
    private List<String> voteFormats, voteCommands;
    private volatile List<String> fakeNames = List.of();
    private String customJoin, customQuit;
    private Npcs npcs;
    Npcs npcs() { return npcs; }
    private Menu menu;
    private Lang lang;
    Lang lang() { return lang; }
    private boolean reportBuilds, reportMilestones;
    private List<Integer> buildSteps = List.of(), hourSteps = List.of();
    private final Map<UUID, Integer> placed = new HashMap<>();   // blocks placed this session
    private final Map<UUID, Long> joinedAt = new HashMap<>();
    private boolean discordOn, reactEvents;
    private String discordChat, discordJoin, discordQuit;

    List<String> fakeNames() { return fakeNames; }
    void debug(String msg) { dbg(msg); }
    private String chatFormat, afkMessage, backMessage;
    volatile int fakeTotal, fakeHere;
    volatile Map<String, Integer> activity = Map.of(); // real + fake players per server, sent by the proxy
    volatile int activityTotal;

    // AuthMe support (reflection, so AuthMe is optional and needs no compile dependency)
    private Object authApi;
    private Method isAuthenticated;
    private final Map<UUID, Boolean> lastState = new HashMap<>();

    // TAB-style sorting teams for fakes
    private final Set<String> ourTeams = new HashSet<>();
    private String lastTeams = "";

    /** Adds settings that are new in this version to config.yml; existing values stay. */
    private void upgradeConfig() {
        var defaults = getConfig().getDefaults();
        if (defaults == null || defaults.getKeys(true).stream().allMatch(k -> getConfig().contains(k, true))) return;
        try {
            java.nio.file.Path file = getDataFolder().toPath().resolve("config.yml");
            java.nio.file.Files.copy(file, file.resolveSibling("config.yml.bak"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (java.io.IOException e) {
            getLogger().warning("could not back up config.yml: " + e.getMessage());
        }
        getConfig().options().copyDefaults(true);
        saveConfig();
        reloadConfig();
        getLogger().info("config.yml updated with new settings (old one saved as config.yml.bak)");
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        upgradeConfig();
        lang = new Lang(this);
        joinLeave = getConfig().getBoolean("join-leave-messages", true);
        chat = getConfig().getBoolean("chat-messages", true);
        events = getConfig().getBoolean("event-messages", true);
        sortTeams = getConfig().getBoolean("tab-sort-teams", true);
        listCommand = getConfig().getBoolean("list-command", true);
        debug = getConfig().getBoolean("debug", true);
        voteFormats = getConfig().getStringList("vote-formats");
        voteCommands = getConfig().getStringList("vote-console-commands");
        if (voteFormats.isEmpty()) voteFormats = List.of("&8[&aVote&8] &f%player% &7voted on &e%site% &7and received &a%reward%&7!");
        customJoin = getConfig().getString("custom-join-message", "&#00FF7A+ &f{PLAYER}");
        customQuit = getConfig().getString("custom-quit-message", "&#FF4D6D- &f{PLAYER}");
        afkMessage = getConfig().getString("afk-message", "&7* {PLAYER} is now AFK.");
        backMessage = getConfig().getString("back-message", "&7* {PLAYER} is no longer AFK.");
        reactEvents = getConfig().getBoolean("report-deaths-and-advancements", true);
        discordOn = getConfig().getBoolean("discordsrv-fake-messages", true) && getServer().getPluginManager().getPlugin("DiscordSRV") != null;
        discordChat = getConfig().getString("discordsrv-chat-format", "**{PLAYER}** \u00bb {MESSAGE}");
        discordJoin = getConfig().getString("discordsrv-join-format", ":inbox_tray: **{PLAYER}** joined the server");
        discordQuit = getConfig().getString("discordsrv-quit-format", ":outbox_tray: **{PLAYER}** left the server");
        chatFormat = getConfig().getString("chat-format", "<%name%> %msg%");
        reportBuilds = getConfig().getBoolean("report-builds", true);
        reportMilestones = getConfig().getBoolean("report-milestones", true);
        buildSteps = getConfig().getIntegerList("build-milestones");
        hourSteps = getConfig().getIntegerList("milestone-hours");
        if (buildSteps.isEmpty()) buildSteps = List.of(100, 500, 1000, 2500);
        if (hourSteps.isEmpty()) hourSteps = List.of(10, 50, 100, 250, 500, 1000);
        for (Player online : Bukkit.getOnlinePlayers()) joinedAt.put(online.getUniqueId(), System.currentTimeMillis());
        getServer().getScheduler().runTaskTimer(this, () -> { for (Player online : Bukkit.getOnlinePlayers()) checkMilestone(online); }, 6000L, 6000L);
        getServer().getMessenger().registerIncomingPluginChannel(this, CHANNEL, this);
        getServer().getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        getServer().getPluginManager().registerEvents(this, this);
        if (getConfig().getBoolean("npcs", true)) {
            npcs = new Npcs(this);
            PluginCommand pc = getCommand("fpnpc");
            if (pc != null) { pc.setExecutor(npcs); pc.setTabCompleter(npcs); }
            getServer().getScheduler().runTaskTimer(this, () -> npcs.tick(fakeNames), 40L, 40L);
            getServer().getScheduler().runTaskTimer(this, () -> npcs.motionTick(), 1L, 1L);
        }
        menu = new Menu(this);
        getServer().getPluginManager().registerEvents(menu, this);
        PluginCommand mc = getCommand("fpmenu");
        if (mc != null) mc.setExecutor(menu);
        if (getServer().getPluginManager().getPlugin("PlaceholderAPI") != null) {
            List<String> ids = new ArrayList<>(getConfig().getStringList("placeholder-identifiers"));
            if (ids.isEmpty()) ids.add("fakeplayers");
            // %bungee_<server>% / %bungee_total% (server selector GUIs) then include the fakes. If PlaceholderAPI's own bungee
            // expansion is installed, delete plugins/PlaceholderAPI/expansions/Expansion-bungee.jar so ours can register.
            if (getConfig().getBoolean("takeover-bungee-expansion", true) && !ids.contains("bungee")) ids.add("bungee");
            for (String id : ids) {
                boolean ok = new Expansion(this, id).register();
                dbg("PlaceholderAPI expansion %" + id + "_...%: " + (ok ? "registered"
                        : id.equals("bungee") ? "NOT registered (delete Expansion-bungee.jar from plugins/PlaceholderAPI/expansions and restart)" : "NOT registered (identifier taken?)"));
            }
        }
        getLogger().info("FakePlayers bridge enabled (teams=" + sortTeams + ", list=" + listCommand + ", events=" + events + ", debug=" + debug + ")");

        if (getConfig().getBoolean("authme-support", true) && getServer().getPluginManager().getPlugin("AuthMe") != null) {
            try {
                Class<?> c = Class.forName("fr.xephi.authme.api.v3.AuthMeApi");
                authApi = c.getMethod("getInstance").invoke(null);
                isAuthenticated = c.getMethod("isAuthenticated", Player.class);
                getServer().getScheduler().runTaskTimer(this, this::pollAuth, 10L, 5L);
                getLogger().info("AuthMe detected: fakes are hidden from unauthenticated players.");
            } catch (Throwable t) {
                authApi = null;
                getLogger().warning("AuthMe found but its API could not be hooked: " + t.getMessage());
            }
        }
    }

    @Override
    public void onDisable() {
        for (Player online : Bukkit.getOnlinePlayers()) flushPlaytime(online);
        if (npcs != null) npcs.removeAll();
        lastTeams = "";
        applyTeams(); // removes our sort teams
        getServer().getMessenger().unregisterIncomingPluginChannel(this, CHANNEL);
        getServer().getMessenger().unregisterOutgoingPluginChannel(this, CHANNEL);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (sortTeams) getServer().getScheduler().runTaskLater(this, this::applyTeams, 10L);
        Player p = e.getPlayer();
        joinedAt.put(p.getUniqueId(), System.currentTimeMillis());
        if (!p.hasPlayedBefore()) getServer().getScheduler().runTaskLater(this, () -> { if (p.isOnline()) sendToProxy(p, "NEW", "", "", ""); }, 40L);
    }

    // ------------------------------------------------------------ build and playtime milestones (fakes react in chat)
    private static final org.bukkit.NamespacedKey[] KEYS = new org.bukkit.NamespacedKey[2];
    private org.bukkit.NamespacedKey playedKey() { if (KEYS[0] == null) KEYS[0] = new org.bukkit.NamespacedKey(this, "played_ms"); return KEYS[0]; }
    private org.bukkit.NamespacedKey milestoneKey() { if (KEYS[1] == null) KEYS[1] = new org.bukkit.NamespacedKey(this, "milestone_h"); return KEYS[1]; }
    private long playedMs(Player p) {
        Long stored = p.getPersistentDataContainer().get(playedKey(), org.bukkit.persistence.PersistentDataType.LONG);
        Long since = joinedAt.get(p.getUniqueId());
        return (stored == null ? 0 : stored) + (since == null ? 0 : System.currentTimeMillis() - since);
    }
    /** Adds the time of the current session to the player's stored playtime. */
    private void flushPlaytime(Player p) {
        Long since = joinedAt.remove(p.getUniqueId());
        if (since == null) return;
        Long stored = p.getPersistentDataContainer().get(playedKey(), org.bukkit.persistence.PersistentDataType.LONG);
        p.getPersistentDataContainer().set(playedKey(), org.bukkit.persistence.PersistentDataType.LONG, (stored == null ? 0 : stored) + (System.currentTimeMillis() - since));
    }
    private void checkMilestone(Player p) {
        if (!reactEvents || !reportMilestones || !p.isOnline()) return;
        long hours = playedMs(p) / 3_600_000L;
        int reached = 0;
        for (int h : hourSteps) if (hours >= h && h > reached) reached = h;
        if (reached == 0) return;
        Integer last = p.getPersistentDataContainer().get(milestoneKey(), org.bukkit.persistence.PersistentDataType.INTEGER);
        if (last != null && last >= reached) return;
        p.getPersistentDataContainer().set(milestoneKey(), org.bukkit.persistence.PersistentDataType.INTEGER, reached);
        sendToProxy(p, "REACT", "milestone", p.getName(), String.valueOf(reached));
    }
    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent e) {
        flushPlaytime(e.getPlayer());
        placed.remove(e.getPlayer().getUniqueId());
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(org.bukkit.event.block.BlockPlaceEvent e) {
        if (!reactEvents || !reportBuilds) return;
        Player p = e.getPlayer();
        int n = placed.merge(p.getUniqueId(), 1, Integer::sum);
        if (buildSteps.contains(n)) sendToProxy(p, "REACT", "build", p.getName(), String.valueOf(n));
    }
    private void dbg(String msg) {
        if (debug) getLogger().info("[debug] " + msg);
    }

    // ------------------------------------------------------------ talking to the proxy

    private void sendToProxy(Player carrier, String type, String a, String b, String c) {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bo);
            out.writeUTF(type); out.writeUTF(a); out.writeUTF(b); out.writeUTF(c);
            carrier.sendPluginMessage(this, CHANNEL, bo.toByteArray());
        } catch (IOException ignored) { }
    }

    /** Used by the /fpmenu GUI: the proxy plugin owns the fakes and applies the edit. */
    void sendEdit(Player p, String name, String field, String value) { sendToProxy(p, "EDIT", name, field, value); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent e) {
        if (reactEvents) sendToProxy(e.getEntity(), "REACT", "death", e.getEntity().getName(), "");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAdvancement(PlayerAdvancementDoneEvent e) {
        String k = e.getAdvancement().getKey().getKey();
        if (!reactEvents || k.startsWith("recipes/") || k.endsWith("/root")) return;
        sendToProxy(e.getPlayer(), "REACT", "adv", e.getPlayer().getName(), "");
    }

    // ------------------------------------------------------------ DiscordSRV (reflection, optional)

    private static String plain(String s) {
        return s.replaceAll("&#[0-9a-fA-F]{6}", "").replaceAll("&[0-9a-fk-orA-FK-OR]", "");
    }

    /** Posts a line to the main DiscordSRV chat channel of this server, like a real join/chat would show. */
    private void discord(String text) {
        if (!discordOn || text == null || text.isBlank()) return;
        try {
            Class<?> srv = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            Object inst = srv.getMethod("getPlugin").invoke(null);
            Object channel = srv.getMethod("getMainTextChannel").invoke(inst);
            if (channel == null) return;
            Class<?> util = Class.forName("github.scarsz.discordsrv.util.DiscordUtil");
            for (java.lang.reflect.Method m : util.getMethods()) {
                if (m.getName().equals("sendMessage") && m.getParameterCount() == 2 && m.getParameterTypes()[1] == String.class) {
                    m.invoke(null, channel, plain(text).replace("@", "@\u200b"));
                    dbg("DiscordSRV: " + plain(text));
                    return;
                }
            }
        } catch (Throwable t) {
            discordOn = false;
            getLogger().warning("DiscordSRV hook failed, fake Discord messages are off: " + t);
        }
    }

    // ------------------------------------------------------------ join / leave lines

    /** custom-join-message / custom-quit-message from config.yml ({PLAYER} = name); empty = vanilla wording. */
    private Component joinLeaveMessage(boolean join, String name) {
        String fmt = join ? customJoin : customQuit;
        if (fmt == null || fmt.isBlank()) {
            return Component.translatable(join ? "multiplayer.player.joined" : "multiplayer.player.left", NamedTextColor.YELLOW, Component.text(name));
        }
        return LEGACY.deserialize(fmt.replace("{player}", "{PLAYER}").replace("%player%", "{PLAYER}"))
                .replaceText(r -> r.matchLiteral("{PLAYER}").replacement(Component.text(name)));
    }

    // ------------------------------------------------------------ /list

    private void sendList(CommandSender to) {
        List<String> names = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) if (!(to instanceof Player v) || v.canSee(p)) names.add(p.getName()); // hide vanished
        names.addAll(fakeNames);
        to.sendMessage(Component.translatable("commands.list.players",
                Component.text(names.size()), Component.text(Bukkit.getMaxPlayers()), Component.text(String.join(", ", names))));
    }

    // Plain "/list" (players and console) counts the fakes on this server; "/list uuids" stays vanilla.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent e) {
        if (!listCommand) return;
        String m = e.getMessage().trim().toLowerCase();
        if (m.equals("/list") || m.equals("/minecraft:list")) {
            e.setCancelled(true);
            sendList(e.getPlayer());
            dbg("/list by " + e.getPlayer().getName() + " -> " + (Bukkit.getOnlinePlayers().size() + fakeNames.size()) + " shown");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onConsoleCommand(ServerCommandEvent e) {
        if (!listCommand) return;
        String m = e.getCommand().trim().toLowerCase();
        if (m.equals("list") || m.equals("minecraft:list")) {
            e.setCancelled(true);
            sendList(e.getSender());
        }
    }

    // ------------------------------------------------------------ fake votes

    private static boolean safe(String s, String regex) { return s != null && s.matches(regex); }

    private void vote(String player, String site, String reward) {
        String fmt = voteFormats.get(ThreadLocalRandom.current().nextInt(voteFormats.size()));
        Component msg = LEGACY.deserialize(fmt)
                .replaceText(r -> r.matchLiteral("%player%").replacement(Component.text(player)))
                .replaceText(r -> r.matchLiteral("%site%").replacement(Component.text(site)))
                .replaceText(r -> r.matchLiteral("%reward%").replacement(Component.text(reward)));
        broadcast(msg);
        dbg("fake vote shown: " + player + " / " + site + " / " + reward);
        // Optional: commands to poke your voting plugin (e.g. a broadcast or vote-party counter). Only values that are safe
        // to put in a command are substituted; anything else skips the command.
        if (!safe(player, "[A-Za-z0-9_]{1,16}") || !safe(site, "[A-Za-z0-9_. -]{1,40}") || !safe(reward, "[A-Za-z0-9_.$+ -]{0,40}")) return;
        for (String c : voteCommands) {
            String cmd = c.replace("%player%", player).replace("%site%", site).replace("%reward%", reward);
            dbg("running vote console command: " + cmd);
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
        }
    }

    // ------------------------------------------------------------ auth

    private boolean authed(Player p) {
        if (authApi == null) return true;
        try { return (boolean) isAuthenticated.invoke(authApi, p); } catch (Throwable t) { return true; }
    }

    private void pollAuth() {
        lastState.keySet().removeIf(id -> Bukkit.getPlayer(id) == null);
        for (Player p : Bukkit.getOnlinePlayers()) {
            boolean now = authed(p);
            Boolean old = lastState.put(p.getUniqueId(), now);
            if (old != null && old == now) continue;
            dbg("auth state of " + p.getName() + ": " + (now ? "authenticated" : "NOT authenticated") + " (reporting to proxy)");
            try {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                DataOutputStream out = new DataOutputStream(bo);
                out.writeUTF("AUTH"); out.writeUTF(now ? "1" : "0"); out.writeUTF(""); out.writeUTF("");
                p.sendPluginMessage(this, CHANNEL, bo.toByteArray());
            } catch (IOException ignored) { }
        }
    }

    // Only authenticated players (and console) receive fake join/leave/chat/event lines.
    private void broadcast(Component msg) {
        for (Player p : Bukkit.getOnlinePlayers()) if (authed(p)) p.sendMessage(msg);
        Bukkit.getConsoleSender().sendMessage(msg);
    }

    // ------------------------------------------------------------ sorting teams

    /**
     * Client tab lists sort by scoreboard-team name, then by player name. TAB puts each real player in a team
     * named <sortKey><name>; we do the same for fakes so they land between real players of the same group.
     */
    private static final Component TEAM_TAG = Component.text("fakeplayers-sort");

    /** Our teams: tagged by display name, or (older builds) "<digits><name>" holding only that name. */
    private boolean isOurTeam(Team t) {
        try {
            if (TEAM_TAG.equals(t.displayName())) return true;
        } catch (IllegalStateException ignored) { }
        Set<String> en = t.getEntries();
        if (en.size() != 1) return false;
        String e = en.iterator().next(), n = t.getName();
        if (Bukkit.getPlayerExact(e) != null) return false; // never touch a real player's team
        return n.length() > e.length() && n.endsWith(e) && n.substring(0, n.length() - e.length()).matches("\\d+");
    }

    private void applyTeams() {
        if (!sortTeams) return;
        Map<String, String> want = new HashMap<>(); // team -> fake name
        if (!lastTeams.isEmpty()) {
            for (String e : lastTeams.split(",")) {
                int i = e.indexOf(':');
                if (i <= 0) continue;
                String name = e.substring(0, i), team = e.substring(i + 1) + name;
                if (team.length() > 16) team = team.substring(0, 16);
                for (int n = 0; want.containsKey(team); n++) { String sfx = Integer.toString(n); team = team.substring(0, Math.min(team.length(), 16 - sfx.length())) + sfx; }
                want.put(team, name);
            }
        }
        Set<Scoreboard> boards = new LinkedHashSet<>();
        boards.add(Bukkit.getScoreboardManager().getMainScoreboard());
        for (Player p : Bukkit.getOnlinePlayers()) boards.add(p.getScoreboard());
        int created = 0, removed = 0;
        for (Scoreboard sb : boards) {
            try {
                for (Map.Entry<String, String> w : want.entrySet()) {
                    Team t = sb.getTeam(w.getKey());
                    if (t == null) { t = sb.registerNewTeam(w.getKey()); t.displayName(TEAM_TAG); created++; }
                    if (!t.hasEntry(w.getValue())) t.addEntry(w.getValue());
                }
                // remove our teams that are no longer wanted (also clears leftovers saved in scoreboard.dat)
                for (Team t : new ArrayList<>(sb.getTeams())) {
                    if (!want.containsKey(t.getName()) && isOurTeam(t)) { t.unregister(); removed++; }
                }
            } catch (IllegalArgumentException | IllegalStateException ex) {
                dbg("team sync problem: " + ex.getMessage());
            }
        }
        ourTeams.clear();
        ourTeams.addAll(want.keySet());
        if (created > 0 || removed > 0) dbg("sort teams synced on " + boards.size() + " scoreboard(s): +" + created + " -" + removed + " (wanted " + want.size() + ")");
    }

    // ------------------------------------------------------------ fake events

    private void event(String kind, String name, String key) {
        if (kind.equals("DEATH")) {
            String[] k = key.split("\\|", 2);
            Component msg = k.length > 1
                    ? Component.translatable(k[0], Component.text(name), Component.translatable(k[1]))
                    : Component.translatable(k[0], Component.text(name));
            broadcast(msg);
        } else {
            Component title = Component.text("[", NamedTextColor.GREEN)
                    .append(Component.translatable(key + ".title"))
                    .append(Component.text("]"));
            broadcast(Component.translatable("chat.type.advancement.task", Component.text(name), title));
        }
    }

    @Override
    public void onPluginMessageReceived(@NotNull String channel, @NotNull Player carrier, byte @NotNull [] message) {
        if (!channel.equals(CHANNEL)) return;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            String type = in.readUTF(), a = in.readUTF(), b = in.readUTF(), c = in.readUTF();
            if (!type.equals("STATE") && !type.equals("TEAMS") && !type.equals("ACTIVITY") && !type.equals("FAKES")) dbg("message from proxy: " + type + " a=" + a + " b=" + b);
            switch (type) {
                case "JOIN" -> { if (joinLeave) { broadcast(joinLeaveMessage(true, a)); discord(discordJoin.replace("{PLAYER}", a)); } }
                case "LEAVE" -> { if (joinLeave) { broadcast(joinLeaveMessage(false, a)); discord(discordQuit.replace("{PLAYER}", a)); } }
                case "CHAT" -> {
                    if (chat) {
                        broadcast(LEGACY.deserialize(chatFormat.replace("%prefix%", a).replace("%name%", b))
                                .replaceText(r -> r.matchLiteral("%msg%").replacement(Component.text(c))));
                        discord(discordChat.replace("{PLAYER}", b).replace("{MESSAGE}", c));
                    }
                }
                case "EVENT" -> { if (events) event(a, b, c); }
                case "TEAMS" -> { lastTeams = a; applyTeams(); }
                case "VOTE" -> vote(a, b, c);
                case "AIREQ" -> {
                    if (npcs != null) {
                        List<String> ids = npcs.directable();
                        if (!ids.isEmpty()) sendToProxy(carrier, "AIASK", String.join(",", ids), String.valueOf(Bukkit.getOnlinePlayers().size()), "");
                    }
                }
                case "AIDO" -> {
                    if (npcs != null) {
                        long ms;
                        try { ms = Long.parseLong(b) * 1000L; } catch (NumberFormatException ex) { ms = 60000L; }
                        for (String pair : a.split(",")) {
                            int i = pair.indexOf('=');
                            if (i > 0) npcs.direct(pair.substring(0, i), pair.substring(i + 1), ms);
                        }
                    }
                }
                case "AFK" -> {
                    String fmt = b.equals("1") ? afkMessage : backMessage;
                    if (fmt != null && !fmt.isBlank()) broadcast(LEGACY.deserialize(fmt.replace("{PLAYER}", a)));
                }
                case "FAKES" -> { if (menu != null) menu.setData(a, b); }
                case "ACTIVITY" -> {
                    Map<String, Integer> m = new HashMap<>();
                    if (!a.isEmpty()) for (String kv : a.split(",")) {
                        int i = kv.indexOf('=');
                        if (i > 0) { try { m.put(kv.substring(0, i), Integer.parseInt(kv.substring(i + 1))); } catch (NumberFormatException ignored) { } }
                    }
                    activity = m;
                    try { activityTotal = Integer.parseInt(b); } catch (NumberFormatException ignored) { }
                }
                case "STATE" -> {
                    sendToProxy(carrier, "HELLO", "", "", ""); // heartbeat for /fp status
                    try { fakeTotal = Integer.parseInt(a); fakeHere = Integer.parseInt(b); } catch (NumberFormatException ignored) { }
                    fakeNames = c.isEmpty() ? List.of() : Arrays.asList(c.split(","));
                }
                default -> { }
            }
        } catch (IOException ignored) { }
    }
}
