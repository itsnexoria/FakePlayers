package xyz.nexoria.fakeplayers;

import com.google.gson.JsonParser;
import com.velocitypowered.api.proxy.server.RegisteredServer;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** The AI chooses what idle NPCs do next. No answer means they keep their scripted behaviour. */
class Director extends Module {
    private static final Pattern ACTION = Pattern.compile("wander|stay|mine|farm|fish|hop|wave|sneak|visit:[A-Za-z0-9_]{1,16}");

    Director(FakePlayers core) { super(core); }

    void schedule() {
        core.proxy.getScheduler().buildTask(core, () -> {
            try {
                if (core.ai.on() && core.cfg.ai.director && !core.paused)
                    for (RegisteredServer s : core.proxy.getAllServers())
                        if (!s.getPlayersConnected().isEmpty() && !core.isAuth(s.getServerInfo().getName()))
                            core.messaging.push(s, "AIREQ", "", "", "");
            } finally { schedule(); }
        }).delay(Math.max(20, core.cfg.ai.directorEverySeconds), TimeUnit.SECONDS).schedule();
    }

    /** npcs = "id,id,..." of the NPCs on that server that may be directed. */
    void ask(String server, String npcs, String players) {
        if (npcs.isEmpty() || !core.cfg.ai.director || core.paused) return;
        core.ai.complete("You direct Minecraft NPCs. Reply with only a JSON object mapping each NPC id to one action: "
                        + "wander, stay, mine, farm, fish, hop, wave, sneak, or visit:<other id>. Keep it varied and believable.",
                "NPCs: " + npcs + "\nPlayers nearby on this server: " + players, true, raw -> {
            if (raw == null) return;
            try {
                int a = raw.indexOf('{'), b = raw.lastIndexOf('}');
                Set<String> ids = new HashSet<>(Arrays.asList(npcs.split(",")));
                List<String> out = new ArrayList<>();
                for (var e : JsonParser.parseString(raw.substring(a, b + 1)).getAsJsonObject().entrySet()) {
                    String action = e.getValue().getAsString();
                    if (ids.contains(e.getKey()) && ACTION.matcher(action).matches()) out.add(e.getKey() + "=" + action);
                }
                if (!out.isEmpty()) core.messaging.sendTo(server, "AIDO", String.join(",", out),
                        String.valueOf(Math.max(20, core.cfg.ai.directorEverySeconds)), "");
            } catch (Exception ex) {
                core.dbg("ai director reply unreadable: %s", ex.toString());
            }
        });
    }
}
