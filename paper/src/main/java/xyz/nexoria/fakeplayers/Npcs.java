package xyz.nexoria.fakeplayers;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.util.*;

/**
 * Shows chosen fake players as Mannequin entities (Paper 1.21.9+) in the world and lets admins edit each one.
 * An NPC is bound to a fake's name: it is shown while that fake is online on this server (or always, if set).
 * The Mannequin API is reached by reflection so a missing/changed API only disables NPCs instead of breaking the bridge.
 */
public class Npcs implements CommandExecutor, TabCompleter {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder().character('&').hexColors().build();
    private static final List<String> SUBS = List.of("create", "remove", "list", "move", "look", "pose", "skin", "name", "equip", "always", "watch", "walk", "activity", "route", "info", "freeze", "tp", "reload");

    private final Bridge plugin;
    private final File file;
    private final NamespacedKey key;
    private YamlConfiguration yml;
    private final Map<String, UUID> live = new HashMap<>();
    private boolean warned;
    private final Map<String, Walker> walkers = new HashMap<>();
    private int motionCount;

    private static class Walker {
        Location target;
        long pauseUntil, nextIdle, watchUntil, ignoreUntil, crouchUntil;
        float yaw, pitch;               // where the head is turning to
        boolean hasLook, sprint;
        double speed, hop, fall = -1;   // fall = ticks into a hop, -1 = on the ground
        int routeStep, workTicks;
        float workYaw;                  // direction to face while working
        long socialUntil, nextSocial;
        String partner, aiAction = "";
        long aiUntil;
        Location crack, water;          // block being "mined" / spot being fished
    }

    /** Used by /fpmenu. */
    List<String> sortedIds() {
        ConfigurationSection all = yml.getConfigurationSection("npcs");
        return all == null ? List.of() : all.getKeys(false).stream().sorted().toList();
    }

    ConfigurationSection settings(String id) { return yml.getConfigurationSection("npcs." + id); }

    /** NPCs the AI may direct: spawned, standing, and not given a job, route or freeze by the owner. */
    List<String> directable() {
        List<String> out = new ArrayList<>();
        for (String id : new ArrayList<>(live.keySet())) {
            ConfigurationSection s = settings(id);
            if (s != null && isFree(s) && entity(id) != null) out.add(id);
            if (out.size() >= 8) break;
        }
        return out;
    }

    private boolean isFree(ConfigurationSection s) {
        return !s.getBoolean("frozen", false) && s.getString("activity", "none").equals("none")
                && s.getStringList("route").isEmpty() && s.getString("pose", "STANDING").equalsIgnoreCase("STANDING");
    }

    void direct(String id, String action, long millis) {
        ConfigurationSection s = settings(id);
        Entity e = entity(id);
        Walker w = walkers.get(id);
        if (s == null || e == null || w == null || !isFree(s)) return;
        endDirection(e, w, s);
        long now = System.currentTimeMillis();
        switch (action) {
            case "wave" -> { if (e instanceof LivingEntity le) le.swingMainHand(); }
            case "hop" -> w.fall = 0;
            case "sneak" -> { e.setPose(Pose.SNEAKING, true); w.crouchUntil = now + 1500; }
            case "stay" -> { w.target = null; w.speed = 0; w.pauseUntil = now + millis; }
            case "wander" -> w.pauseUntil = now;
            case "mine", "farm", "fish" -> {
                w.aiAction = action;
                w.aiUntil = now + millis;
                w.target = null;
                w.speed = 0;
                w.workYaw = e.getLocation().getYaw();
                if (e instanceof LivingEntity le && le.getEquipment() != null && s.getItemStack("equipment.hand") == null)
                    le.getEquipment().setItemInMainHand(new ItemStack(tool(action)));
            }
            default -> {
                if (!action.startsWith("visit:") || (s.contains("walk") && s.getDouble("walk") == 0)) return;
                Entity o = entity(action.substring(6));
                if (o == null || o.equals(e) || !o.getWorld().equals(e.getWorld()) || o.getLocation().distanceSquared(e.getLocation()) > 256) return;
                w.target = o.getLocation().add(Math.random() < 0.5 ? 1.5 : -1.5, 0, 0);
                w.pauseUntil = now;
            }
        }
    }

    private void endDirection(Entity e, Walker w, ConfigurationSection s) {
        if (w.aiAction.isEmpty()) return;
        w.aiAction = "";
        w.aiUntil = 0;
        stopWork(e, w);
        if (e instanceof LivingEntity le && le.getEquipment() != null && s.getItemStack("equipment.hand") == null)
            le.getEquipment().setItemInMainHand(null);
    }

    private static Material tool(String activity) {
        return switch (activity) {
            case "mine" -> Material.IRON_PICKAXE;
            case "farm" -> Material.IRON_HOE;
            default -> Material.FISHING_ROD;
        };
    }

    public Npcs(Bridge plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "npcs.yml");
        this.key = new NamespacedKey(plugin, "npc");
        load();
    }

    private void load() {
        plugin.getDataFolder().mkdirs();
        yml = YamlConfiguration.loadConfiguration(file);
    }

    private void save() {
        try {
            yml.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save npcs.yml: " + e.getMessage());
        }
    }

    private Set<String> ids() {
        ConfigurationSection s = yml.getConfigurationSection("npcs");
        return s == null ? Set.of() : s.getKeys(false);
    }

    // ------------------------------------------------------------ lifecycle

    public void tick(Collection<String> onlineHere) {
        Set<String> online = new HashSet<>();
        for (String n : onlineHere) online.add(n.toLowerCase(Locale.ROOT));
        Set<String> known = ids();
        for (String id : new ArrayList<>(known)) {
            ConfigurationSection s = yml.getConfigurationSection("npcs." + id);
            if (s == null) continue;
            boolean show = s.getBoolean("always", false) || online.contains(id);
            Entity e = entity(id);
            if (show && e == null) spawn(id, s);
            else if (!show && e != null) { stopWork(e, walkers.remove(id)); e.remove(); live.remove(id); }
        }
        for (String id : new ArrayList<>(live.keySet())) {
            if (!known.contains(id)) {
                Entity e = entity(id);
                if (e != null) e.remove();
                live.remove(id);
            }
        }
    }

    public void removeAll() {
        for (String id : new ArrayList<>(live.keySet())) {
            Entity e = entity(id);
            if (e != null) e.remove();
        }
        live.clear();
    }

    private Entity entity(String id) {
        UUID u = live.get(id);
        if (u == null) return null;
        Entity e = Bukkit.getEntity(u);
        if (e == null || !e.isValid()) { live.remove(id); return null; }
        return e;
    }

    private void spawn(String id, ConfigurationSection s) {
        World w = Bukkit.getWorld(s.getString("world", ""));
        if (w == null) return;
        Location loc = new Location(w, s.getDouble("x"), s.getDouble("y"), s.getDouble("z"), (float) s.getDouble("yaw"), (float) s.getDouble("pitch"));
        if (!w.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) return;
        Entity e = null;
        try {
            EntityType type = (EntityType) EntityType.class.getField("MANNEQUIN").get(null);
            e = w.spawnEntity(loc, type);
            e.setPersistent(false);
            e.setInvulnerable(true);
            e.setSilent(true);
            e.getPersistentDataContainer().set(key, PersistentDataType.STRING, id);
            e.customName(LEGACY.deserialize(s.getString("name", "&f" + s.getString("fake", id))));
            e.setCustomNameVisible(true);
            try { e.setPose(Pose.valueOf(s.getString("pose", "STANDING").toUpperCase(Locale.ROOT)), true); } catch (IllegalArgumentException ignored) { }
            applyProfile(e, s.getString("skin", s.getString("fake", id)));
            reflect(e, "setImmovable", new Class<?>[]{boolean.class}, true);
            reflect(e, "setDescription", new Class<?>[]{Component.class}, new Object[]{null});
            if (e instanceof LivingEntity le) {
                le.setCollidable(false);
                EntityEquipment eq = le.getEquipment();
                if (eq != null) {
                    ItemStack it;
                    if ((it = s.getItemStack("equipment.helmet")) != null) eq.setHelmet(it);
                    if ((it = s.getItemStack("equipment.chest")) != null) eq.setChestplate(it);
                    if ((it = s.getItemStack("equipment.legs")) != null) eq.setLeggings(it);
                    if ((it = s.getItemStack("equipment.boots")) != null) eq.setBoots(it);
                    if ((it = s.getItemStack("equipment.hand")) != null) eq.setItemInMainHand(it);
                    if ((it = s.getItemStack("equipment.offhand")) != null) eq.setItemInOffHand(it);
                    Material tool = switch (s.getString("activity", "none")) {
                        case "mine" -> Material.IRON_PICKAXE;
                        case "farm" -> Material.IRON_HOE;
                        case "fish" -> Material.FISHING_ROD;
                        default -> null;
                    };
                    if (tool != null && s.getItemStack("equipment.hand") == null) eq.setItemInMainHand(new ItemStack(tool));
                }
            }
            live.put(id, e.getUniqueId());
            plugin.debug("NPC spawned: " + id + " in " + w.getName());
        } catch (Throwable t) {
            if (e != null) e.remove();
            if (!warned) {
                warned = true;
                plugin.getLogger().warning("NPC spawn failed (needs Paper 1.21.9+ with the Mannequin entity): " + t);
            }
        }
    }

    private void applyProfile(Entity e, String skinName) throws Exception {
        Class<?> rp = Class.forName("io.papermc.paper.datacomponent.item.ResolvableProfile");
        Object builder = rp.getMethod("resolvableProfile").invoke(null);
        Class<?> bc = Class.forName("io.papermc.paper.datacomponent.item.ResolvableProfile$Builder");
        builder = bc.getMethod("name", String.class).invoke(builder, skinName);
        Object profile = bc.getMethod("build").invoke(builder);
        Class.forName("org.bukkit.entity.Mannequin").getMethod("setProfile", rp).invoke(e, profile);
    }

    private void reflect(Entity e, String method, Class<?>[] types, Object... args) {
        try {
            Class.forName("org.bukkit.entity.Mannequin").getMethod(method, types).invoke(e, args);
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------ motion (looking at players, walking around)

    private void lookAt(Walker w, Location from, Location to) {
        double dx = to.getX() - from.getX(), dz = to.getZ() - from.getZ();
        double dy = to.getY() - (from.getY() + 1.62);
        w.yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        w.pitch = (float) Math.max(-60, Math.min(60, -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)))));
    }

    /** Turns part of the way each tick, fast at first and settling, like a mouse movement. */
    private static float turn(float from, float to, float max) {
        float d = ((to - from) % 360 + 540) % 360 - 180;
        return from + Math.max(-max, Math.min(max, d * 0.3f));
    }

    /** The spot moved onto the ground there (slabs, paths, stairs, one step up or down), or null if it can't stand there. */
    private Location ground(Location l) {
        for (int dy = 1; dy >= -2; dy--) {
            Block b = l.clone().add(0, dy, 0).getBlock();
            if (b.isLiquid()) return null;
            if (b.isPassable()) continue;
            double top = b.getBoundingBox().getMaxY(), rise = top - l.getY();
            if (rise > 1.05) return null;   // wall or fence
            if (rise < -1.05) return null;  // drop too high
            Location c = l.clone();
            c.setY(top);
            boolean room = c.clone().add(0, 0.1, 0).getBlock().getRelative(0, 1, 0).isPassable()
                    && (c.clone().add(0, 0.1, 0).getBlock().isPassable() || c.clone().add(0, 0.1, 0).getBlock().equals(b));
            return room ? c : null;
        }
        return null;
    }

    private void idle(Entity e, Walker w, ConfigurationSection s, long now) {
        w.nextIdle = now + 1500 + (long) (Math.random() * 4500);
        double r = Math.random();
        if (r < 0.5) {          // glance around
            w.yaw = (float) (e.getLocation().getYaw() + Math.random() * 140 - 70);
            w.pitch = (float) (Math.random() * 40 - 15);
        } else if (r < 0.65) {  // punch the air
            if (e instanceof LivingEntity le) le.swingMainHand();
        } else if (r < 0.75) {  // hop
            w.fall = 0;
        } else if (r < 0.83 && s.getString("pose", "STANDING").equalsIgnoreCase("STANDING")) {
            e.setPose(Pose.SNEAKING, true);
            w.crouchUntil = now + 250 + (long) (Math.random() * 900);
        }                       // else: just stand
    }

    /** Every tick: walk with acceleration, turn the head smoothly, glance at players and fidget. */
    public void motionTick() {
        if (live.isEmpty() || Bukkit.getOnlinePlayers().isEmpty()) return; // nobody to see it
        motionCount++;
        long now = System.currentTimeMillis();
        double defaultRadius = plugin.getConfig().getDouble("npc-default-walk-radius", 4);
        for (String id : new ArrayList<>(live.keySet())) {
            Entity e = entity(id);
            ConfigurationSection s = yml.getConfigurationSection("npcs." + id);
            if (e == null || s == null) continue;
            if (s.getBoolean("frozen", false) || e.getWorld().getPlayers().isEmpty()) continue;
            boolean watch = s.getBoolean("watch", true);
            boolean standing = s.getString("pose", "STANDING").equalsIgnoreCase("STANDING");
            double radius = standing ? s.getDouble("walk", defaultRadius) : 0;
            Walker w = walkers.computeIfAbsent(id, k -> new Walker());
            Location cur = e.getLocation();
            if (!w.hasLook) { w.yaw = w.workYaw = cur.getYaw(); w.pitch = cur.getPitch(); w.hasLook = true; w.pauseUntil = now + (long) (Math.random() * 5000); }
            if (w.crouchUntil > 0 && now >= w.crouchUntil) { e.setPose(Pose.STANDING, true); w.crouchUntil = 0; }

            Location next = cur.clone();
            next.setY(cur.getY() - w.hop); // ground position

            List<String> route = s.getStringList("route");
            String activity = s.getString("activity", "none");
            if (!w.aiAction.isEmpty() && (now >= w.aiUntil || !activity.equals("none") || !route.isEmpty())) endDirection(e, w, s);
            boolean aiWork = !w.aiAction.isEmpty();
            if (aiWork) activity = w.aiAction;
            boolean working = standing && !activity.equals("none");
            if (aiWork || (working && !s.contains("walk"))) radius = 0; // workers stay at their spot unless told otherwise

            if (standing && w.target == null && now >= w.pauseUntil && now >= w.socialUntil) {
                Location home = new Location(e.getWorld(), s.getDouble("x"), s.getDouble("y"), s.getDouble("z"));
                if (!route.isEmpty()) {
                    String[] pt = route.get(Math.floorMod(w.routeStep++, route.size())).split(",");
                    try {
                        w.target = new Location(e.getWorld(), Double.parseDouble(pt[0]), Double.parseDouble(pt[1]), Double.parseDouble(pt[2]));
                        w.workYaw = Float.parseFloat(pt[3]);
                    } catch (RuntimeException ex) { w.pauseUntil = now + 5000; } // hand-edited bad point
                } else if (radius > 0) {
                    double ang = Math.random() * Math.PI * 2, r = Math.random() * radius;
                    w.target = home.add(Math.cos(ang) * r, 0, Math.sin(ang) * r);
                } else if (working && !aiWork && home.distanceSquared(next) > 0.4) {
                    w.target = home;
                    w.workYaw = (float) s.getDouble("yaw");
                }
                if (w.target != null) { w.sprint = Math.random() < 0.2; stopWork(e, w); }
            }

            if (w.target != null && standing) {
                double dx = w.target.getX() - next.getX(), dz = w.target.getZ() - next.getZ();
                double dist = Math.sqrt(dx * dx + dz * dz);
                if (dist < 0.25) {
                    w.target = null;
                    w.speed = 0;
                    w.pauseUntil = now + (working ? 8000 + (long) (Math.random() * 15000)
                            : route.isEmpty() ? 1000 + (long) (Math.random() * Math.random() * 15000) : 500 + (long) (Math.random() * 2500));
                } else {
                    double max = Math.min(w.sprint ? 0.28 : 0.215, 0.05 + dist * 0.2);
                    w.speed = Math.min(max, w.speed + 0.03);
                    w.yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                    w.pitch = 5f;
                    Location step = next.clone().add(dx / dist * w.speed, 0, dz / dist * w.speed);
                    Location ok = ground(step);
                    if (ok == null) { w.target = null; w.speed = 0; w.pauseUntil = now + 800; }
                    else {
                        if (ok.getY() - next.getY() > 0.6 && w.fall < 0) w.fall = 0; // jump full blocks, step up slabs
                        next = ok;
                        if (w.sprint && w.fall < 0 && Math.random() < 0.03) w.fall = 0;
                    }
                }
            } else if (now < w.socialUntil) {
                chat(e, w, cur);
            } else if (working) {
                work(e, w, activity, cur);
            } else {
                if (standing && now >= w.nextSocial && plugin.getConfig().getBoolean("npc-social", true)) meet(id, e, w, now);
                // standing: notice a nearby player for a while, then lose interest
                Player near = null;
                double best = 49; // 7 blocks
                if (watch && motionCount % 4 == 0 && now >= w.ignoreUntil) {
                    for (Player p : e.getWorld().getPlayers()) {
                        double d = p.getLocation().distanceSquared(cur);
                        if (d < best) { best = d; near = p; }
                    }
                    if (near != null) {
                        if (w.watchUntil == 0) w.watchUntil = now + 2000 + (long) (Math.random() * 5000);
                        if (now < w.watchUntil) lookAt(w, cur, near.getEyeLocation());
                        else { w.watchUntil = 0; w.ignoreUntil = now + 3000 + (long) (Math.random() * 6000); }
                    }
                }
                if (near == null && now >= w.nextIdle) idle(e, w, s, now);
            }

            w.hop = 0;
            if (w.fall >= 0) {
                w.fall++;
                w.hop = 0.42 * w.fall - 0.04 * w.fall * w.fall;
                if (w.hop <= 0) { w.hop = 0; w.fall = -1; }
            }
            next.setY(next.getY() + w.hop);
            next.setYaw(turn(cur.getYaw(), w.yaw, 24f));
            next.setPitch(turn(cur.getPitch(), w.pitch, 14f));
            if (!next.equals(cur)) e.teleport(next);
        }
    }

    // ------------------------------------------------------------ NPCs with each other

    /** Two idle NPCs close together stop, face each other and "talk" for a few seconds. */
    private void meet(String id, Entity e, Walker w, long now) {
        w.nextSocial = now + 1000;
        for (String other : live.keySet()) {
            Walker o = walkers.get(other);
            ConfigurationSection os = yml.getConfigurationSection("npcs." + other);
            if (other.equals(id) || o == null || os == null || o.target != null || now < o.nextSocial
                    || !os.getString("activity", "none").equals("none") || !os.getString("pose", "STANDING").equalsIgnoreCase("STANDING")) continue;
            UUID u = live.get(other);
            Entity oe = u == null ? null : Bukkit.getEntity(u);
            if (oe == null || !oe.getWorld().equals(e.getWorld()) || oe.getLocation().distanceSquared(e.getLocation()) > 25) continue;
            long until = now + 3000 + (long) (Math.random() * 5000);
            w.partner = other; o.partner = id;
            w.socialUntil = o.socialUntil = until;
            w.pauseUntil = o.pauseUntil = until + 500;
            w.nextSocial = o.nextSocial = until + 30000 + (long) (Math.random() * 30000);
            return;
        }
    }

    private void chat(Entity e, Walker w, Location cur) {
        UUID u = live.get(w.partner);
        Entity o = u == null ? null : Bukkit.getEntity(u);
        if (o == null || !o.getWorld().equals(e.getWorld())) { w.socialUntil = 0; return; }
        lookAt(w, cur, o.getLocation().add(0, 1.62, 0));
        if (w.crouchUntil == 0 && Math.random() < 0.02) {
            if (Math.random() < 0.7) { e.setPose(Pose.SNEAKING, true); w.crouchUntil = System.currentTimeMillis() + 200; }
            else if (e instanceof LivingEntity le) le.swingMainHand();
        }
    }

    // ------------------------------------------------------------ activities (animation only, the world is never changed)

    private Location ahead(Location from, float yaw, double dist, int dy) {
        double r = Math.toRadians(yaw);
        return from.clone().add(-Math.sin(r) * dist, dy, Math.cos(r) * dist);
    }

    private void work(Entity e, Walker w, String activity, Location cur) {
        int t = w.workTicks++;
        LivingEntity le = e instanceof LivingEntity l ? l : null;
        if (le == null) return;
        switch (activity) {
            case "mine" -> {
                if (w.crack == null) {
                    for (int dy : new int[]{1, 0, -1}) {
                        Location c = ahead(cur, w.workYaw, 1.2, dy);
                        if (!c.getBlock().isPassable()) { w.crack = c.getBlock().getLocation(); break; }
                    }
                    if (w.crack == null) return; // nothing in front to mine
                }
                lookAt(w, cur, w.crack.clone().add(0.5, 0.5, 0.5));
                if (t % 6 == 0) le.swingMainHand();
                if (t % 8 == 0) {
                    float progress = (t % 80) / 80f;
                    for (Player p : e.getWorld().getPlayers())
                        if (p.getLocation().distanceSquared(cur) < 576) p.sendBlockDamage(w.crack, progress, e.getEntityId());
                    e.getWorld().playSound(w.crack, w.crack.getBlock().getBlockData().getSoundGroup().getHitSound(), 0.4f, 0.8f);
                }
                if (t % 80 == 79) { stopWork(e, w); w.workYaw += (float) (Math.random() * 40 - 20); }
            }
            case "farm" -> {
                Location c = ahead(cur, w.workYaw + (t / 60 % 3 - 1) * 35, 1.1, 0);
                lookAt(w, cur, c);
                if (t % 60 == 0) e.setPose(Pose.SNEAKING, true);
                if (t % 60 == 35) e.setPose(Pose.STANDING, true);
                if (t % 60 == 15) {
                    le.swingMainHand();
                    e.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, c.clone().add(0, 0.3, 0), 3, 0.2, 0.1, 0.2);
                }
            }
            case "fish" -> {
                if (w.water == null) {
                    if (t % 40 != 0) return;
                    search:
                    for (int turn = 0; turn < 360; turn += 45)
                        for (int d = 2; d <= 6; d++)
                            for (int dy = 0; dy >= -3; dy--) {
                                Location c = ahead(cur, w.workYaw + turn, d, dy);
                                if (c.getBlock().getType() == Material.WATER) { w.water = c.getBlock().getLocation().add(0.5, 0.9, 0.5); break search; }
                            }
                    if (w.water == null) return;
                    le.swingMainHand(); // cast
                    w.workTicks = 1;
                    return;
                }
                lookAt(w, cur, w.water);
                if (t % 15 == 0) e.getWorld().spawnParticle(Particle.FISHING, w.water, 2, 0.1, 0, 0.1, 0.01);
                if (t > 120 && Math.random() < 0.008) { // bite: splash, reel in, cast again later
                    e.getWorld().spawnParticle(Particle.SPLASH, w.water, 20, 0.2, 0.1, 0.2);
                    e.getWorld().playSound(w.water, Sound.ENTITY_FISHING_BOBBER_SPLASH, 0.6f, 1f);
                    le.swingMainHand();
                    w.water = null;
                    w.workTicks = 1;
                }
            }
            default -> { }
        }
    }

    private void stopWork(Entity e, Walker w) {
        if (w == null) return;
        if (w.crack != null)
            for (Player p : e.getWorld().getPlayers()) p.sendBlockDamage(w.crack, 0f, e.getEntityId());
        w.crack = w.water = null;
        w.workTicks = 0;
        if (e.getPose() == Pose.SNEAKING) e.setPose(Pose.STANDING, true);
    }

    // ------------------------------------------------------------ commands

    private void setLocation(ConfigurationSection s, Location l) {
        s.set("world", l.getWorld().getName());
        s.set("x", l.getX());
        s.set("y", l.getY());
        s.set("z", l.getZ());
        s.set("yaw", (double) l.getYaw());
        s.set("pitch", (double) l.getPitch());
    }

    private static ItemStack orNull(ItemStack it) { return it == null || it.getType().isAir() ? null : it; }

    private void respawn(String id) {
        Entity e = entity(id);
        if (e != null) { e.remove(); live.remove(id); }
        tick(plugin.fakeNames());
    }

    private void showRoute(Player p, List<String> pts) {
        if (p == null) return;
        if (pts.isEmpty()) { p.sendMessage("No route points."); return; }
        int n = 1;
        for (String point : pts) {
            String[] v = point.split(",");
            try {
                double x = Double.parseDouble(v[0]), y = Double.parseDouble(v[1]), z = Double.parseDouble(v[2]);
                for (double h = 0; h <= 2; h += 0.25) p.spawnParticle(Particle.HAPPY_VILLAGER, x, y + h, z, 1);
                p.sendMessage("#" + n++ + ": " + Math.round(x) + " " + Math.round(y) + " " + Math.round(z));
            } catch (RuntimeException ex) { p.sendMessage("#" + n++ + ": unreadable point"); }
        }
    }

    private static List<String> match(Collection<String> options, String typed) {
        String t = typed.toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(t)).toList();
    }

    private void forget(String id) {
        Entity e = entity(id);
        Walker w = walkers.remove(id);
        if (e != null) stopWork(e, w);
    }

    private void help(CommandSender s) {
        s.sendMessage("/fpnpc create <fake> | remove <fake> | list | move <fake> | look <fake> | pose <fake> <pose>");
        s.sendMessage("/fpnpc skin <fake> <account> | name <fake> <text with & codes> | equip <fake> | always <fake> <on|off> | tp <fake> | reload");
        s.sendMessage("/fpnpc watch <fake> <on|off> (turn towards nearby players) | walk <fake> <radius|0> (wander around its spot)");
        s.sendMessage("/fpnpc activity <fake> <mine|farm|fish|none> | route <fake> <add|undo|show|clear>");
        s.sendMessage("/fpnpc info <fake> | freeze <fake> <on|off>");
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, @NotNull String[] a) {
        if (a.length == 0) { help(sender); return true; }
        String sub = a[0].toLowerCase(Locale.ROOT);
        if (sub.equals("list")) {
            if (ids().isEmpty()) sender.sendMessage("No NPCs yet. Stand where you want one and run /fpnpc create <fake>.");
            for (String id : ids()) {
                ConfigurationSection s = yml.getConfigurationSection("npcs." + id);
                if (s == null) continue;
                sender.sendMessage(s.getString("fake", id) + " | " + s.getString("world") + " " + Math.round(s.getDouble("x")) + " "
                        + Math.round(s.getDouble("y")) + " " + Math.round(s.getDouble("z")) + " | pose " + s.getString("pose", "STANDING")
                        + " | skin " + s.getString("skin", s.getString("fake", id)) + " | always " + s.getBoolean("always", false)
                        + " | " + (entity(id) != null ? "spawned" : "hidden"));
            }
            return true;
        }
        if (sub.equals("reload")) { load(); sender.sendMessage("npcs.yml reloaded."); return true; }
        if (a.length < 2 || !SUBS.contains(sub)) { help(sender); return true; }

        String id = a[1].toLowerCase(Locale.ROOT);
        Player p = sender instanceof Player pl ? pl : null;
        boolean needsPlayer = List.of("create", "move", "look", "equip", "tp").contains(sub);
        if (needsPlayer && p == null) { sender.sendMessage("Run this in game."); return true; }

        if (sub.equals("create")) {
            if (!a[1].matches("[A-Za-z0-9_]{1,16}")) { sender.sendMessage("Invalid name."); return true; }
            if (yml.contains("npcs." + id)) { sender.sendMessage("That NPC exists already. Use /fpnpc move " + a[1] + " to move it."); return true; }
            ConfigurationSection s = yml.createSection("npcs." + id);
            s.set("fake", a[1]);
            s.set("pose", "STANDING");
            setLocation(s, p.getLocation());
            save();
            respawn(id);
            sender.sendMessage("NPC for " + a[1] + " created here. It shows while that fake is online on this server (/fpnpc always " + a[1] + " on to keep it).");
            return true;
        }
        ConfigurationSection s = yml.getConfigurationSection("npcs." + id);
        if (s == null) { sender.sendMessage("No NPC for '" + a[1] + "'. /fpnpc list"); return true; }

        switch (sub) {
            case "remove" -> {
                Entity e = entity(id);
                if (e != null) { stopWork(e, walkers.get(id)); e.remove(); }
                live.remove(id);
                walkers.remove(id);
                yml.set("npcs." + id, null);
                save();
                sender.sendMessage("Removed.");
                return true;
            }
            case "tp" -> {
                World w = Bukkit.getWorld(s.getString("world", ""));
                if (w == null) { sender.sendMessage("World not loaded."); return true; }
                p.teleport(new Location(w, s.getDouble("x"), s.getDouble("y"), s.getDouble("z"), (float) s.getDouble("yaw"), (float) s.getDouble("pitch")));
                return true;
            }
            case "move" -> { setLocation(s, p.getLocation()); walkers.remove(id); }
            case "look" -> { s.set("yaw", (double) p.getLocation().getYaw()); s.set("pitch", (double) p.getLocation().getPitch()); }
            case "pose" -> {
                if (a.length < 3) { sender.sendMessage("Poses: " + Arrays.toString(Pose.values())); return true; }
                try { s.set("pose", Pose.valueOf(a[2].toUpperCase(Locale.ROOT)).name()); }
                catch (IllegalArgumentException ex) { sender.sendMessage("Unknown pose. Poses: " + Arrays.toString(Pose.values())); return true; }
            }
            case "skin" -> {
                if (a.length < 3) { sender.sendMessage("/fpnpc skin " + a[1] + " <account name>"); return true; }
                s.set("skin", a[2]);
            }
            case "name" -> {
                if (a.length < 3) { sender.sendMessage("/fpnpc name " + a[1] + " <text, & colours and &#RRGGBB>"); return true; }
                s.set("name", String.join(" ", Arrays.copyOfRange(a, 2, a.length)));
            }
            case "equip" -> {
                PlayerInventory inv = p.getInventory();
                s.set("equipment.helmet", orNull(inv.getHelmet()));
                s.set("equipment.chest", orNull(inv.getChestplate()));
                s.set("equipment.legs", orNull(inv.getLeggings()));
                s.set("equipment.boots", orNull(inv.getBoots()));
                s.set("equipment.hand", orNull(inv.getItemInMainHand()));
                s.set("equipment.offhand", orNull(inv.getItemInOffHand()));
            }
            case "watch" -> {
                if (a.length < 3) { sender.sendMessage("/fpnpc watch " + a[1] + " <on|off>"); return true; }
                s.set("watch", a[2].equalsIgnoreCase("on") || a[2].equalsIgnoreCase("true"));
            }
            case "walk" -> {
                if (a.length < 3) { sender.sendMessage("/fpnpc walk " + a[1] + " <radius in blocks, 0 = off>"); return true; }
                try { s.set("walk", Math.max(0, Math.min(30, Double.parseDouble(a[2])))); }
                catch (NumberFormatException ex) { sender.sendMessage("Radius must be a number."); return true; }
                walkers.remove(id);
            }
            case "activity" -> {
                if (a.length < 3 || !List.of("mine", "farm", "fish", "none").contains(a[2].toLowerCase(Locale.ROOT))) {
                    sender.sendMessage("/fpnpc activity " + a[1] + " <mine|farm|fish|none>  (face the block/water, then /fpnpc move and look)");
                    return true;
                }
                s.set("activity", a[2].toLowerCase(Locale.ROOT));
                forget(id);
            }
            case "route" -> {
                String op = a.length < 3 ? "" : a[2].toLowerCase(Locale.ROOT);
                List<String> pts = new ArrayList<>(s.getStringList("route"));
                if (op.equals("add")) {
                    if (p == null || !p.getWorld().getName().equals(s.getString("world"))) { sender.sendMessage("Stand in the NPC's world."); return true; }
                    Location l = p.getLocation();
                    pts.add(String.format(Locale.ROOT, "%.2f,%.2f,%.2f,%.1f", l.getX(), l.getY(), l.getZ(), l.getYaw()));
                } else if (op.equals("clear")) {
                    pts.clear();
                } else if (op.equals("undo")) {
                    if (!pts.isEmpty()) pts.remove(pts.size() - 1);
                } else if (op.equals("show")) {
                    showRoute(p, pts);
                    return true;
                } else {
                    sender.sendMessage("/fpnpc route " + a[1] + " <add|undo|show|clear>  (" + pts.size() + " points, walked in a loop, straight lines)");
                    return true;
                }
                s.set("route", pts);
                forget(id);
            }
            case "info" -> {
                sender.sendMessage(s.getString("fake", id) + ": activity " + s.getString("activity", "none") + ", pose " + s.getString("pose", "STANDING")
                        + ", walk " + (s.contains("walk") ? String.valueOf(s.getDouble("walk")) : "default") + ", route " + s.getStringList("route").size()
                        + " points, watch " + s.getBoolean("watch", true) + ", always " + s.getBoolean("always", false)
                        + ", frozen " + s.getBoolean("frozen", false) + ", " + (entity(id) != null ? "spawned" : "hidden"));
                return true;
            }
            case "freeze" -> {
                if (a.length < 3) { sender.sendMessage("/fpnpc freeze " + a[1] + " <on|off>"); return true; }
                s.set("frozen", a[2].equalsIgnoreCase("on"));
                forget(id);
            }
            case "always" -> {
                if (a.length < 3) { sender.sendMessage("/fpnpc always " + a[1] + " <on|off>"); return true; }
                s.set("always", a[2].equalsIgnoreCase("on") || a[2].equalsIgnoreCase("true"));
            }
            default -> { help(sender); return true; }
        }
        save();
        respawn(id);
        sender.sendMessage("Updated " + a[1] + ": " + sub);
        return true;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, @NotNull String[] a) {
        if (a.length == 1) return match(SUBS, a[0]);
        if (a.length == 2) {
            Set<String> out = new LinkedHashSet<>(ids());
            if (a[0].equalsIgnoreCase("create")) out.addAll(plugin.fakeNames());
            return match(out, a[1]);
        }
        if (a.length == 3 && a[0].equalsIgnoreCase("pose")) {
            List<String> out = new ArrayList<>();
            for (Pose pose : Pose.values()) out.add(pose.name());
            return out;
        }
        if (a.length == 3 && a[0].equalsIgnoreCase("activity")) return match(List.of("mine", "farm", "fish", "none"), a[2]);
        if (a.length == 3 && a[0].equalsIgnoreCase("route")) return match(List.of("add", "undo", "show", "clear"), a[2]);
        if (a.length == 3 && (a[0].equalsIgnoreCase("always") || a[0].equalsIgnoreCase("watch") || a[0].equalsIgnoreCase("freeze"))) return match(List.of("on", "off"), a[2]);
        return List.of();
    }
}
