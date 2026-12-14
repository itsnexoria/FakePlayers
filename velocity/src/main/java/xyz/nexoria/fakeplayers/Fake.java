package xyz.nexoria.fakeplayers;

import com.velocitypowered.api.util.GameProfile;
import java.util.UUID;

public class Fake {
    public final UUID id;
    public final String name;
    public volatile String prefix;
    public volatile String sortKey;
    public volatile Config.Personality personality;
    public volatile String server;
    public volatile String suffix = "";
    public volatile String rankName = "";
    public volatile String flag = "";
    public volatile GameProfile profile;
    public volatile int latency;
    public volatile long leaveAt, nextMove, afkUntil, joinedAt;

    public volatile boolean leaving;

    public boolean afk() { return afkUntil > 0; }

    public Fake(UUID id, String name, String prefix, String sortKey, Config.Personality personality, String server) {
        this.id = id; this.name = name; this.prefix = prefix; this.sortKey = sortKey; this.personality = personality; this.server = server;
    }
}
