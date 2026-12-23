package xyz.nexoria.fakeplayers;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;

import java.util.*;

/** /fpmenu: browse and edit the fakes in an inventory. Changes are sent to the proxy plugin, which owns the fakes. */
public class Menu implements Listener, CommandExecutor {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private final Bridge plugin;
    private volatile List<String[]> data = new ArrayList<>(); // name, server, rank, personality, ping
    private volatile List<String> ranks = List.of(), personalities = List.of(), servers = List.of(), maintenance = List.of();
    private volatile Map<String, String> state = Map.of();
    private final Map<UUID, String[]> prompts = new java.util.concurrent.ConcurrentHashMap<>(); // player -> {fake, field}

    static class Holder implements InventoryHolder {
        final String kind;   // "main", "net", "list", "edit", "npcs" or "npc"
        final int page;
        final String fake;
        Inventory inv;
        Holder(String kind, int page, String fake) { this.kind = kind; this.page = page; this.fake = fake; }
        @Override public @NotNull Inventory getInventory() { return inv; }
    }

    public Menu(Bridge plugin) { this.plugin = plugin; }

    /** FAKES message from the proxy: a = "name;server;rank;personality;ping,...", b = "ranks=a|b;pers=a|b;servers=a|b". */
    public void setData(String list, String meta) {
        List<String[]> out = new ArrayList<>();
        if (!list.isEmpty()) for (String e : list.split(",")) {
            String[] p = e.split(";", -1);
            if (p.length >= 5) out.add(p);
        }
        out.sort(Comparator.comparing((String[] x) -> x[1]).thenComparing(x -> x[0].toLowerCase()));
        data = out;
        for (String part : meta.split(";")) {
            int i = part.indexOf('=');
            if (i < 0) continue;
            List<String> vals = part.substring(i + 1).isEmpty() ? List.of() : Arrays.asList(part.substring(i + 1).split("\\|"));
            switch (part.substring(0, i)) {
                case "ranks" -> ranks = vals;
                case "pers" -> personalities = vals;
                case "servers" -> servers = vals;
                case "maint" -> maintenance = vals;
                case "state" -> {
                    Map<String, String> m = new HashMap<>();
                    for (String v : vals) { int c = v.indexOf(':'); if (c > 0) m.put(v.substring(0, c), v.substring(c + 1)); }
                    state = m;
                }
                default -> { }
            }
        }
    }

    // ------------------------------------------------------------ opening

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, @NotNull String[] a) {
        if (!(sender instanceof Player p)) { sender.sendMessage("Run this in game."); return true; }
        if (servers.isEmpty()) { p.sendMessage(Component.text("No data from the proxy yet (it sends the list every few seconds while players are online). Try again in a moment.", NamedTextColor.RED)); return true; }
        openMain(p);
        return true;
    }

    private ItemStack item(Material m, String name, String... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(Component.text(name, NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false));
        List<Component> l = new ArrayList<>();
        for (String s : lore) l.add(Component.text(s, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        meta.lore(l);
        it.setItemMeta(meta);
        return it;
    }

    void openList(Player p, int page) {
        List<String[]> d = data;
        int pages = Math.max(1, (d.size() + 44) / 45);
        page = Math.max(0, Math.min(page, pages - 1));
        Holder h = new Holder("list", page, null);
        h.inv = Bukkit.createInventory(h, 54, Component.text("Fake players (" + d.size() + ")"));
        for (int i = 0; i < 45; i++) {
            int idx = page * 45 + i;
            if (idx >= d.size()) break;
            String[] f = d.get(idx);
            h.inv.setItem(i, item(Material.NAME_TAG, f[0], "Server: " + f[1], "Rank: " + f[2], "Personality: " + f[3], "Ping: " + f[4] + "ms", "", "Click to edit"));
        }
        if (page > 0) h.inv.setItem(45, item(Material.ARROW, "Previous page"));
        h.inv.setItem(49, item(Material.EMERALD, "Add a fake", "Click, then type a name in chat"));
        h.inv.setItem(48, item(Material.OAK_DOOR, "Main menu"));
        if (page < pages - 1) h.inv.setItem(53, item(Material.ARROW, "Next page"));
        p.openInventory(h.inv);
    }

    void openEdit(Player p, String name) {
        String[] f = data.stream().filter(x -> x[0].equalsIgnoreCase(name)).findFirst().orElse(null);
        if (f == null) { p.sendMessage(Component.text(name + " is not online any more.", NamedTextColor.RED)); openList(p, 0); return; }
        Holder h = new Holder("edit", 0, f[0]);
        h.inv = Bukkit.createInventory(h, 27, Component.text("Edit " + f[0]));
        h.inv.setItem(10, item(Material.GOLDEN_HELMET, "Rank: " + f[2], "Click: next rank"));
        h.inv.setItem(11, item(Material.BOOK, "Personality: " + f[3], "Click: next personality"));
        h.inv.setItem(12, item(Material.COMPASS, "Server: " + f[1], "Click: move to the next server"));
        h.inv.setItem(13, item(Material.PAPER, "Flag", "Click, then type the flag in chat"));
        h.inv.setItem(14, item(Material.PLAYER_HEAD, "Skin", "Click, then type an account name"));
        h.inv.setItem(15, item(Material.STRING, "Tab suffix", "Click, then type the suffix"));
        h.inv.setItem(16, item(Material.WRITABLE_BOOK, "Say something", "Click, then type the message"));
        h.inv.setItem(19, item(Material.ARMOR_STAND, "Create NPC here", "Spawns an NPC for this fake", "at your position"));
        h.inv.setItem(20, item(Material.TNT, "Reset overrides", "Back to a random look"));
        h.inv.setItem(21, item(Material.RED_BED, "Toggle AFK"));
        h.inv.setItem(22, item(Material.ARROW, "Back"));
        h.inv.setItem(25, item(Material.BARRIER, "Remove from the server", "The fake leaves now"));
        p.openInventory(h.inv);
    }

    // ------------------------------------------------------------ clicks

    private String next(List<String> list, String current) {
        if (list.isEmpty()) return null;
        for (int i = 0; i < list.size(); i++) if (list.get(i).equalsIgnoreCase(current)) return list.get((i + 1) % list.size());
        return list.get(0);
    }

    private void patch(String name, int column, String value) {
        List<String[]> d = data;
        for (String[] f : d) if (f[0].equalsIgnoreCase(name)) f[column] = value;
    }

    @EventHandler
    public void onDrag(org.bukkit.event.inventory.InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Holder) e.setCancelled(true);
    }
    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Holder h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != e.getInventory()) return;
        int slot = e.getSlot();
        if (h.kind.equals("list")) {
            if (slot == 45 && h.page > 0) openList(p, h.page - 1);
            else if (slot == 53) openList(p, h.page + 1);
            else if (slot == 48) openMain(p);
            else if (slot == 49) prompt(p, "", "add", "Type the name of the fake to add");
            else if (slot >= 0 && slot < 45) {
                int idx = h.page * 45 + slot;
                if (idx < data.size()) openEdit(p, data.get(idx)[0]);
            }
            return;
        }
        if (h.kind.equals("main")) { clickMain(p, slot); return; }
        if (h.kind.equals("net")) { clickNet(p, e, slot); return; }
        if (h.kind.equals("npcs")) { clickNpcs(p, h.page, slot); return; }
        if (h.kind.equals("npc")) { clickNpc(p, e, h.fake, slot); return; }
        String name = h.fake;
        String[] f = data.stream().filter(x -> x[0].equalsIgnoreCase(name)).findFirst().orElse(null);
        if (f == null) { openList(p, 0); return; }
        switch (slot) {
            case 10 -> { String v = next(ranks, f[2]); if (v != null) { plugin.sendEdit(p, name, "rank", v); patch(name, 2, v); openEdit(p, name); } }
            case 11 -> { String v = next(personalities, f[3]); if (v != null) { plugin.sendEdit(p, name, "personality", v); patch(name, 3, v); openEdit(p, name); } }
            case 12 -> { String v = next(servers, f[1]); if (v != null) { plugin.sendEdit(p, name, "server", v); patch(name, 1, v); openEdit(p, name); } }
            case 13 -> prompt(p, name, "flag", "Type the flag exactly as your flag placeholder shows it");
            case 14 -> prompt(p, name, "skin", "Type the account name to take the skin from");
            case 15 -> prompt(p, name, "suffix", "Type the tab suffix (& colour codes work)");
            case 16 -> prompt(p, name, "say", "Type what " + name + " should say");
            case 19 -> { p.closeInventory(); p.performCommand("fpnpc create " + name); }
            case 20 -> { plugin.sendEdit(p, name, "reset", ""); p.sendMessage(Component.text("Reset " + name + ". The list refreshes in a few seconds.", NamedTextColor.GREEN)); p.closeInventory(); }
            case 21 -> { plugin.sendEdit(p, name, "away", ""); p.closeInventory(); }
            case 22 -> openList(p, 0);
            case 25 -> { plugin.sendEdit(p, name, "remove", ""); p.sendMessage(Component.text(name + " is leaving.", NamedTextColor.GREEN)); p.closeInventory(); }
            default -> { }
        }
    }

    // ------------------------------------------------------------ main, network and NPC screens

    private Holder screen(String kind, int page, String id, int size, String title) {
        Holder h = new Holder(kind, page, id);
        h.inv = Bukkit.createInventory(h, size, Component.text(title));
        return h;
    }

    void openMain(Player p) {
        Holder h = screen("main", 0, null, 27, "FakePlayers");
        h.inv.setItem(11, item(Material.NAME_TAG, "Fake players (" + data.size() + ")", "Edit, add, remove"));
        h.inv.setItem(13, item(Material.ARMOR_STAND, "NPCs on this server", "Everything /fpnpc does"));
        h.inv.setItem(15, item(Material.COMPARATOR, "Network controls", "Affects the whole network"));
        p.openInventory(h.inv);
    }

    private void clickMain(Player p, int slot) {
        if (slot == 11) openList(p, 0);
        else if (slot == 13) openNpcs(p, 0);
        else if (slot == 15) openNet(p);
    }

    private static final Map<Integer, String[]> TOGGLES = Map.of( // slot -> {key, label}
            10, new String[]{"pause", "Paused"}, 11, new String[]{"chat", "Fake chat"}, 12, new String[]{"ai", "AI replies"},
            13, new String[]{"afk", "AFK"}, 14, new String[]{"msg", "/msg replies"}, 15, new String[]{"votes", "Vote messages"},
            16, new String[]{"events", "Events"}, 21, new String[]{"director", "AI NPC director"}, 19, new String[]{"welcome", "Welcome new players"}, 20, new String[]{"ping", "Count in server ping"});

    private void openNet(Player p) {
        if (!p.hasPermission("fakeplayers.admin")) { p.sendMessage(Component.text("You need fakeplayers.admin.", NamedTextColor.RED)); return; }
        Holder h = screen("net", 0, null, 54, "Network controls");
        TOGGLES.forEach((slot, t) -> {
            boolean on = "1".equals(state.get(t[0]));
            h.inv.setItem(slot, item(on ? Material.LIME_DYE : Material.GRAY_DYE, t[1] + ": " + (on ? "on" : "off"), "Click to switch"));
        });
        h.inv.setItem(22, item(Material.IRON_INGOT, "Minimum fakes: " + state.get("min"), "Left +1, right -1, shift 5"));
        h.inv.setItem(23, item(Material.GOLD_INGOT, "Maximum fakes: " + state.get("max"), "Left +1, right -1, shift 5"));
        h.inv.setItem(25, item(Material.SPYGLASS, "Status", "Shown in chat"));
        h.inv.setItem(28, item(Material.EMERALD, "Add a fake", "Type a name in chat"));
        h.inv.setItem(29, item(Material.CLOCK, "Reload config"));
        h.inv.setItem(30, item(Material.TNT, "Remove all fakes", "Shift-click to confirm"));
        List<String> sv = servers;
        for (int i = 0; i < Math.min(9, sv.size()); i++) {
            boolean m = maintenance.contains(sv.get(i).toLowerCase(Locale.ROOT));
            h.inv.setItem(36 + i, item(m ? Material.REDSTONE_BLOCK : Material.GRASS_BLOCK, sv.get(i) + (m ? " (maintenance)" : ""),
                    "Click: maintenance on/off", "Shift-click: fake a restart"));
        }
        h.inv.setItem(49, item(Material.OAK_DOOR, "Main menu"));
        p.openInventory(h.inv);
    }

    private void clickNet(Player p, InventoryClickEvent e, int slot) {
        if (!p.hasPermission("fakeplayers.admin")) return;
        if (slot == 49) { openMain(p); return; }
        if (slot == 28) { prompt(p, "", "add", "Type the name of the fake to add"); return; }
        String key = null, value = "";
        if (TOGGLES.containsKey(slot)) key = TOGGLES.get(slot)[0];
        else if (slot == 22 || slot == 23) {
            key = slot == 22 ? "min" : "max";
            value = String.valueOf((e.isRightClick() ? -1 : 1) * (e.isShiftClick() ? 5 : 1));
        } else if (slot == 25) key = "status";
        else if (slot == 29) key = "reload";
        else if (slot == 30 && e.isShiftClick()) key = "clear";
        else if (slot >= 36 && slot < 45 && slot - 36 < servers.size()) {
            key = e.isShiftClick() ? "restart" : "maintenance";
            value = servers.get(slot - 36);
        }
        if (key == null) return;
        plugin.sendEdit(p, key, "ctl", value);
        if (key.equals("status")) { p.closeInventory(); return; }
        Bukkit.getScheduler().runTaskLater(plugin, () -> { // the proxy sends the new state back
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof Holder h && h.kind.equals("net")) openNet(p);
        }, 10L);
    }

    private void openNpcs(Player p, int page) {
        Npcs npcs = plugin.npcs();
        if (npcs == null || !p.hasPermission("fakeplayers.npc")) { p.sendMessage(Component.text("NPCs are not available to you here.", NamedTextColor.RED)); return; }
        List<String> ids = npcs.sortedIds();
        Holder h = screen("npcs", page, null, 54, "NPCs (" + ids.size() + ")");
        for (int i = 0; i < 45 && page * 45 + i < ids.size(); i++) {
            String id = ids.get(page * 45 + i);
            h.inv.setItem(i, item(Material.PLAYER_HEAD, id, "Activity: " + npcs.settings(id).getString("activity", "none"), "Click to edit"));
        }
        if (page > 0) h.inv.setItem(45, item(Material.ARROW, "Previous page"));
        h.inv.setItem(48, item(Material.OAK_DOOR, "Main menu"));
        h.inv.setItem(49, item(Material.EMERALD, "Create NPC here", "Type a fake's name in chat"));
        if ((page + 1) * 45 < ids.size()) h.inv.setItem(53, item(Material.ARROW, "Next page"));
        p.openInventory(h.inv);
    }

    private void clickNpcs(Player p, int page, int slot) {
        if (plugin.npcs() == null) return;
        List<String> ids = plugin.npcs().sortedIds();
        if (slot == 45 && page > 0) openNpcs(p, page - 1);
        else if (slot == 53 && (page + 1) * 45 < ids.size()) openNpcs(p, page + 1);
        else if (slot == 48) openMain(p);
        else if (slot == 49) prompt(p, "", "npccreate", "Type the fake's name for the new NPC");
        else if (slot >= 0 && slot < 45 && page * 45 + slot < ids.size()) openNpc(p, ids.get(page * 45 + slot));
    }

    private void openNpc(Player p, String id) {
        org.bukkit.configuration.ConfigurationSection s = plugin.npcs() == null ? null : plugin.npcs().settings(id);
        if (s == null) { openNpcs(p, 0); return; }
        Holder h = screen("npc", 0, id, 45, "NPC " + id);
        h.inv.setItem(10, item(Material.ENDER_PEARL, "Move here"));
        h.inv.setItem(11, item(Material.ENDER_EYE, "Look where I look"));
        h.inv.setItem(12, item(Material.COMPASS, "Teleport to it"));
        h.inv.setItem(13, item(Material.IRON_CHESTPLATE, "Copy my equipment"));
        h.inv.setItem(14, item(Material.PAINTING, "Skin", "Type an account name"));
        h.inv.setItem(15, item(Material.NAME_TAG, "Name tag", "Type the text"));
        h.inv.setItem(16, item(Material.ARMOR_STAND, "Pose: " + s.getString("pose", "STANDING"), "Click: next"));
        h.inv.setItem(19, item(Material.IRON_PICKAXE, "Activity: " + s.getString("activity", "none"), "Click: next"));
        h.inv.setItem(20, item(Material.LEATHER_BOOTS, "Walk radius: " + (s.contains("walk") ? s.getDouble("walk") : "default"), "Click: 2, 4, 8, 0 (still)"));
        h.inv.setItem(21, item(Material.LIME_DYE, "Route: add this spot", s.getStringList("route").size() + " points"));
        h.inv.setItem(22, item(Material.ORANGE_DYE, "Route: undo last point"));
        h.inv.setItem(23, item(Material.GLOWSTONE_DUST, "Route: show"));
        h.inv.setItem(24, item(Material.RED_DYE, "Route: clear", "Shift-click to confirm"));
        h.inv.setItem(28, item(Material.SPYGLASS, "Watch players: " + s.getBoolean("watch", true)));
        h.inv.setItem(29, item(Material.BEACON, "Always visible: " + s.getBoolean("always", false)));
        h.inv.setItem(30, item(Material.BLUE_ICE, "Frozen: " + s.getBoolean("frozen", false)));
        h.inv.setItem(34, item(Material.BARRIER, "Delete NPC", "Shift-click to confirm"));
        h.inv.setItem(40, item(Material.ARROW, "Back"));
        p.openInventory(h.inv);
    }

    private void clickNpc(Player p, InventoryClickEvent e, String id, int slot) {
        if (slot == 40) { openNpcs(p, 0); return; }
        org.bukkit.configuration.ConfigurationSection s = plugin.npcs() == null ? null : plugin.npcs().settings(id);
        if (s == null || !p.hasPermission("fakeplayers.npc")) return;
        String cmd = null;
        switch (slot) {
            case 10 -> cmd = "move " + id;
            case 11 -> cmd = "look " + id;
            case 12 -> { p.closeInventory(); p.performCommand("fpnpc tp " + id); return; }
            case 13 -> cmd = "equip " + id;
            case 14 -> { prompt(p, id, "npc:skin", "Type the account name"); return; }
            case 15 -> { prompt(p, id, "npc:name", "Type the name tag"); return; }
            case 16 -> cmd = "pose " + id + " " + next(List.of("STANDING", "SNEAKING", "SLEEPING", "SWIMMING"), s.getString("pose", "STANDING"));
            case 19 -> cmd = "activity " + id + " " + next(List.of("none", "mine", "farm", "fish"), s.getString("activity", "none"));
            case 20 -> cmd = "walk " + id + " " + next(List.of("2", "4", "8", "0"), s.contains("walk") ? String.valueOf((int) s.getDouble("walk")) : "");
            case 21 -> cmd = "route " + id + " add";
            case 22 -> cmd = "route " + id + " undo";
            case 23 -> { p.closeInventory(); p.performCommand("fpnpc route " + id + " show"); return; }
            case 24 -> { if (e.isShiftClick()) cmd = "route " + id + " clear"; }
            case 28 -> cmd = "watch " + id + " " + (s.getBoolean("watch", true) ? "off" : "on");
            case 29 -> cmd = "always " + id + " " + (s.getBoolean("always", false) ? "off" : "on");
            case 30 -> cmd = "freeze " + id + " " + (s.getBoolean("frozen", false) ? "off" : "on");
            case 34 -> { if (e.isShiftClick()) { p.performCommand("fpnpc remove " + id); openNpcs(p, 0); } return; }
            default -> { }
        }
        if (cmd == null) return;
        p.performCommand("fpnpc " + cmd);
        openNpc(p, id);
    }

    private void prompt(Player p, String fake, String field, String text) {
        p.closeInventory();
        prompts.put(p.getUniqueId(), new String[]{fake, field});
        p.sendMessage(Component.text(text + " (or type cancel).", NamedTextColor.YELLOW));
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent e) { prompts.remove(e.getPlayer().getUniqueId()); }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent e) {
        String[] pr = prompts.get(e.getPlayer().getUniqueId());
        if (pr == null) return;
        e.setCancelled(true);
        prompts.remove(e.getPlayer().getUniqueId());
        String text = PLAIN.serialize(e.message()).trim();
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (text.equalsIgnoreCase("cancel") || text.isEmpty()) { p.sendMessage(Component.text("Cancelled.", NamedTextColor.GRAY)); return; }
            if (pr[1].startsWith("npc")) { // NPC prompts run the matching command
                if (pr[1].equals("npccreate")) p.performCommand("fpnpc create " + text);
                else p.performCommand("fpnpc " + pr[1].substring(4) + " " + pr[0] + " " + text);
                return;
            }
            String fake = pr[0].isEmpty() ? text : pr[0];
            plugin.sendEdit(p, fake, pr[1], pr[0].isEmpty() ? "" : text);
            p.sendMessage(Component.text("Sent: " + pr[1] + " for " + fake + ". The list refreshes in a few seconds.", NamedTextColor.GREEN));
        });
    }
}
