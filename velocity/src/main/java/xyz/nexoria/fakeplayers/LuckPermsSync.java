package xyz.nexoria.fakeplayers;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Copies prefix, suffix and weight of LuckPerms groups onto fake ranks that set "lpGroup" in config.json.
 * LuckPerms is optional and reached by reflection, so there is nothing extra to install.
 */
class LuckPermsSync extends Module {
    private volatile boolean absent;

    LuckPermsSync(FakePlayers core) { super(core); }

    void schedule(long delaySeconds) {
        proxy.getScheduler().buildTask(core, () -> {
            try {
                sync();
            } catch (Throwable t) {
                core.dbg("LuckPerms sync failed: %s", t.toString());
            } finally {
                if (!absent) schedule(Math.max(30, core.cfg.luckperms.syncSeconds));
            }
        }).delay(delaySeconds, TimeUnit.SECONDS).schedule();
    }

    @SuppressWarnings("unchecked")
    void sync() throws Exception {
        if (!core.cfg.luckperms.enabled) return;
        Object lp;
        try {
            lp = Class.forName("net.luckperms.api.LuckPermsProvider").getMethod("get").invoke(null);
        } catch (ClassNotFoundException e) {
            absent = true;
            logger.warn("FakePlayers: luckperms.enabled is on but LuckPerms is not installed on the proxy");
            return;
        } catch (InvocationTargetException e) {
            core.dbg("LuckPerms is not ready yet: %s", String.valueOf(e.getCause()));
            return;
        }
        Object groups = Class.forName("net.luckperms.api.LuckPerms").getMethod("getGroupManager").invoke(lp);
        Method load = Class.forName("net.luckperms.api.model.group.GroupManager").getMethod("loadGroup", String.class);
        for (Config.Rank r : core.cfg.ranks) {
            if (r.lpGroup == null || r.lpGroup.isBlank()) continue;
            CompletableFuture<Optional<Object>> fut = (CompletableFuture<Optional<Object>>) load.invoke(groups, r.lpGroup.trim());
            fut.thenAccept(opt -> {
                if (opt.isPresent()) apply(r, opt.get());
                else core.dbg("LuckPerms group '%s' for rank %s does not exist", r.lpGroup, r.name);
            }).exceptionally(t -> {
                core.dbg("LuckPerms group %s failed: %s", r.lpGroup, t.toString());
                return null;
            });
        }
    }

    private void apply(Config.Rank r, Object group) {
        try {
            Object cached = Class.forName("net.luckperms.api.model.PermissionHolder").getMethod("getCachedData").invoke(group);
            Object meta = Class.forName("net.luckperms.api.cacheddata.CachedDataManager").getMethod("getMetaData").invoke(cached);
            Class<?> metaType = Class.forName("net.luckperms.api.cacheddata.CachedMetaData");
            String prefix = (String) metaType.getMethod("getPrefix").invoke(meta);
            String suffix = (String) metaType.getMethod("getSuffix").invoke(meta);
            OptionalInt weight = (OptionalInt) Class.forName("net.luckperms.api.model.group.Group").getMethod("getWeight").invoke(group);
            if (prefix != null && !prefix.isEmpty() && !prefix.endsWith(" ")) prefix += " "; // LuckPerms prefixes have no trailing space
            boolean changed = false;
            if (prefix != null && !prefix.equals(r.prefix)) { r.prefix = prefix; changed = true; }
            if (suffix != null && !suffix.equals(r.suffix)) { r.suffix = suffix; changed = true; }
            if (core.cfg.luckperms.sortFromWeight && weight.isPresent()) {
                String key = String.format("%03d", Math.max(0, Math.min(999, 999 - weight.getAsInt())));
                if (!key.equals(r.sortKey)) { r.sortKey = key; changed = true; }
            }
            if (!changed) return;
            core.dbg("LuckPerms: rank %s now prefix='%s' suffix='%s' sortKey=%s", r.name, r.prefix, r.suffix, r.sortKey);
            for (Fake f : fakes) {
                if (!f.rankName.equalsIgnoreCase(r.name) || core.editor.ov(f.name, "rank") != null) continue;
                f.prefix = r.prefix;
                f.suffix = r.suffix == null ? "" : r.suffix;
                f.sortKey = r.sortKey;
            }
        } catch (Throwable t) {
            core.dbg("LuckPerms group read failed for %s: %s", r.name, t.toString());
        }
    }
}
