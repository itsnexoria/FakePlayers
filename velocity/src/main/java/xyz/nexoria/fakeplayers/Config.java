package xyz.nexoria.fakeplayers;

import java.util.*;

public class Config {
    public int min = 6, max = 24;
    public String timezone = "Africa/Johannesburg";
    // activity multiplier per hour of day (0-23) in the timezone above: 0 = min players, 1 = max players
    public double[] curve = {0.25, 0.18, 0.12, 0.10, 0.10, 0.12, 0.18, 0.25, 0.35, 0.45, 0.50, 0.55,
            0.60, 0.60, 0.62, 0.65, 0.70, 0.78, 0.88, 0.95, 1.00, 0.95, 0.70, 0.45};
    public int[] stayMinutes = {8, 120};
    public int tickSeconds = 6;
    public int[] latency = {18, 130};
    public boolean updatePingCount = true;
    public int sampleSize = 12;
    public Map<String, Integer> servers = new LinkedHashMap<>();
    public int[] moveEverySeconds = {300, 1500};
    public int movePercent = 35;
    public List<Rank> ranks = new ArrayList<>();
    public boolean addRankPresets = true;   // one-time: adds the missing preset ranks, then turns itself off
    public List<Personality> personalities = new ArrayList<>();
    public List<String> skinFallbackPool = new ArrayList<>(List.of("jeb_", "Dinnerbone", "Grumm"));
    public Names names = new Names();
    public Chat chat = new Chat();
    public Events events = new Events();
    public Votes votes = new Votes();
    public Commands commands = new Commands();
    public Tab tab = new Tab();
    public Discord discord = new Discord();
    public Msg msg = new Msg();
    public Regulars regulars = new Regulars();
    public Afk afk = new Afk();
    public History history = new History();
    public Restarts restarts = new Restarts();
    public Ai ai = new Ai();
    public Perms perms = new Perms();
    public LuckPerms luckperms = new LuckPerms();
    /** Per-server population: min/max/curve override the global ones for that server (omit a field to inherit). */
    public Map<String, ServerProfile> serverProfiles = new LinkedHashMap<>();
    /** Language file: lang/<code>.properties in the plugin folder. */
    public String lang = "en";
    public boolean menu = true; // lets the Paper /fpmenu GUI edit fakes
    // Detailed console logging ([debug] lines). Turn off once everything works.
    public boolean debug = true;
    // Servers where unauthenticated players sit (LimboAuth/limbo/auth lobby). Fakes are hidden there and never placed there.
    public List<String> authServers = new ArrayList<>(List.of("limbo", "auth", "login"));
    // Each real player online lowers the fake target by this much, so a busy server doesn't look padded.
    public double reducePerRealPlayer = 0.5;

    /**
     * sortKey = the leading characters of the TAB scoreboard-team name for this group, so fakes sort
     * between real players exactly like their group would. Copy it from a real player in that group
     * (e.g. /tab debug <player> shows the team name). The fake's team is sortKey + name (max 16 chars).
     */
    public static class Rank {
        public String name = "default";
        public String prefix = "&7";
        public String sortKey = "900";
        public String suffix = "";      // tab-name suffix, e.g. what %luckperms_suffix% gives for that group
        public int weight = 1;
        public String lpGroup = "";     // LuckPerms group to copy prefix, suffix and weight from (needs luckperms.enabled)
        public String permission = "";  // marks real players with this rank; "" = group.<name> (LuckPerms on the proxy)
        public Rank() { }
        public Rank(String name, String prefix, String sortKey, int weight) {
            this.name = name; this.prefix = prefix; this.sortKey = sortKey; this.weight = weight;
        }
    }

    public static class Personality {
        public String name = "casual";
        public int weight = 10;          // how common when randomly assigned
        public int talkative = 10;       // relative chance to be the one who speaks
        public boolean lowercase = false;
        public boolean capitalize = false;
        public boolean punctuation = true;
        public boolean stretch = false;  // adds "!!!"
        public int typoPercent = -1;     // -1 = use chat.typoPercent
        public List<String> suffixes = new ArrayList<>();
        public int suffixPercent = 0;
        public Personality() { }
        public Personality(String name, int weight, int talkative, boolean lower, boolean cap, boolean punct, boolean stretch, int typo, int suffixPercent, String... suffixes) {
            this.name = name; this.weight = weight; this.talkative = talkative; this.lowercase = lower; this.capitalize = cap;
            this.punctuation = punct; this.stretch = stretch; this.typoPercent = typo; this.suffixPercent = suffixPercent;
            this.suffixes = new ArrayList<>(Arrays.asList(suffixes));
        }
    }

    public static class Names {
        public boolean generate = true;  // auto-generate realistic names into generated.txt (kept, so they act like regulars)
        public int poolSize = 120;
    }

    public static class Events {
        public boolean enabled = true;
        public int[] everySeconds = {240, 900};
        public List<String> servers = new ArrayList<>(List.of("smp", "vanilla", "skyblock"));
        public int deathPercent = 35;
        public List<String> deathKeys = new ArrayList<>(List.of(
                "death.attack.fall", "death.attack.drown", "death.attack.lava", "death.attack.onFire", "death.attack.inFire",
                "death.attack.starve", "death.attack.cactus", "death.attack.explosion", "death.fell.accident.generic",
                "death.attack.mob|entity.minecraft.zombie", "death.attack.mob|entity.minecraft.spider",
                "death.attack.arrow|entity.minecraft.skeleton", "death.attack.explosion.player|entity.minecraft.creeper"));
        // title key = <entry>.title (vanilla translation keys)
        public List<String> advancementKeys = new ArrayList<>(List.of(
                "advancements.story.root", "advancements.story.mine_stone", "advancements.story.upgrade_tools",
                "advancements.story.smelt_iron", "advancements.story.obtain_armor", "advancements.story.lava_bucket",
                "advancements.story.iron_tools", "advancements.story.form_obsidian", "advancements.story.mine_diamond",
                "advancements.story.enter_the_nether", "advancements.nether.root", "advancements.husbandry.root",
                "advancements.husbandry.plant_seed", "advancements.husbandry.breed_an_animal", "advancements.adventure.root"));
    }

    public static class Votes {
        public boolean enabled = true;
        public int[] everySeconds = {420, 1500};
        // Backends where votes are processed (VotingPlugin BlockedServers excluded): the fake votes on the server it is on. "*" = any.
        public List<String> servers = new ArrayList<>(List.of("smp", "skyblock", "arcanesmp"));
        public List<String> sites = new ArrayList<>(List.of("TopG", "Planet Minecraft", "Minecraft-MP", "MinecraftServers.org", "Top Minecraft Servers", "Minecraft Buzz"));
        public int[] sitesPerSession = {1, 6};   // a voter votes on several sites in a row
        public int[] gapSeconds = {4, 18};       // between those votes
        public int cooldownHours = 12;           // same fake does not vote again before this (VoteDelay of your sites)
        public List<String> rewards = new ArrayList<>(List.of("1x Vote Key", "$500", "Vote Crate Key + 1000 coins"));
    }

    /** Override Velocity's own /glist and /server so their counts and lists include the fakes. Needs a proxy restart to change. */
    public static class Commands {
        public boolean glist = true;
        public boolean server = true;
    }

    /**
     * TAB placeholders (registered through TAB's API, no TAB dependency needed to run):
     * %<prefix>_activity_<server>% and %<prefix>_activity_total% = real + fake players,
     * %<prefix>_name_N% / %<prefix>_rawname_N% = Nth fake on the viewer's server (for layout fixed slots).
     */
    public static class Tab {
        public boolean enabled = true;
        public List<String> prefixes = new ArrayList<>(List.of("fakeplayers", "slabfakeplayers"));
        public Map<String, String> aliases = new LinkedHashMap<>();
        public int nameSlots = 24;
        // Registers the activity/name placeholders directly in TAB's API on the proxy (values are Strings, TAB 6.x requires that).
        // Proxy-registered placeholders win over a backend PlaceholderAPI expansion with the same name (e.g. your existing slabfakeplayers).
        public boolean apiPlaceholders = true;
        // Also take over TAB's own %online_<server>% and %online% so they count the fakes (lets your TAB config keep the standard placeholders).
        public boolean overrideOnline = true;
        // Order the whole tab list (fakes and real players) by rank, then name. Needs 1.21.2+ clients.
        public boolean listOrder = true;
        // Real player name -> rank name, for players without the rank's permission.
        public Map<String, String> playerRanks = new LinkedHashMap<>();
        // How a fake's name looks in the tab list. Copy the shape of your real players (TAB groups.yml: tabprefix + customtabname + tabsuffix).
        // {ping} = coloured "45ms " like your %ping% replacement, {flag} = one entry of `flags`, {prefix} {name} {suffix}.
        public String nameFormat = "{ping}&r{flag} &f{name}{suffix}";
        // Exactly what your flag placeholder returns for different countries (run /tab parse <player> %slabcountryflags_flag%).
        // Repeat an entry to make it more common. Empty = no flag shown.
        public List<String> flags = new ArrayList<>();
        // Only needed if TAB scoreboard-teams sorting is ON. With it off (yours) leave false so fakes sort by name with real players.
        public boolean sortTeams = false;
    }

    /**
     * Keeps Discord voice channels like "Lobby • 12/50" up to date with real + fake players, through Discord's REST API.
     * Needs a bot token with Manage Channels on those channels. Turn off any other bot/plugin that renames the same channels.
     * Discord only allows about 2 renames per 10 minutes per channel, so minIntervalSeconds should stay at 330 or more.
     */
    public static class Discord {
        public boolean enabled = false;
        public String botToken = "";
        public int minIntervalSeconds = 330;
        public List<DiscordChannel> channels = new ArrayList<>();

        public Discord() {
            channels.add(new DiscordChannel("lobby", "\uD83D\uDFE2 Lobby \u2022 {online}/{max}"));
            channels.add(new DiscordChannel("skyblock", "\uD83C\uDFDD\uFE0F Skyblock \u2022 {online}/{max}"));
            channels.add(new DiscordChannel("kitpvp", "\u2694\uFE0F KitPvP \u2022 {online}/{max}"));
            channels.add(new DiscordChannel("smp", "\uD83C\uDF3F SMP \u2022 {online}/{max}"));
            channels.add(new DiscordChannel("vanilla", "\u26CF\uFE0F \u2022 Vanilla \u2022 {online}/{max}"));
        }
    }

    /** server = a Velocity server name, or "*" for the whole network. */
    public static class DiscordChannel {
        public String server = "lobby";
        public String channelId = "";
        public String format = "{online}/{max}";
        public int max = 50;
        public DiscordChannel() { }
        public DiscordChannel(String server, String format) { this.server = server; this.format = format; }
    }

    public static class Chat {
        public boolean enabled = true;
        public int[] ambientEverySeconds = {90, 300};
        public boolean reactToPlayers = true;
        public int reactPercent = 55;
        public int[] reactDelaySeconds = {3, 9};
        public int reactCooldownSeconds = 20;
        public int greetPercent = 40;
        public int[] greetDelaySeconds = {4, 12};
        public int typoPercent = 6;
        public boolean reactToEvents = true;       // react to real deaths and advancements
        public int reactEventPercent = 45;
        public int[] reactEventDelaySeconds = {2, 8};
        public int mentionReplyPercent = 75;       // answer when someone says a fake's name
        public int conversationPercent = 35;       // chance another fake answers an ambient line (rolled again each turn)
        public int conversationMaxTurns = 3;       // replies per conversation
        public int[] conversationDelaySeconds = {3, 9};
        public boolean welcomeNew = true;          // fakes welcome first-time players (needs the bridge)
        public int welcomeMaxFakes = 2;
        public int helloPercent = 25;              // a joining fake says hi (@hello lines)
        public boolean reactToBuilds = true;       // react to real players' build milestones (needs the bridge)
        public boolean reactToMilestones = true;   // react to playtime milestones
        public int friendGreetPercent = 40;        // a joining fake greets its friend when they are online
        public int byePercent = 25;                // a leaving fake says bye first (@bye lines)
    }

    /** /msg /tell /r /tpa to a fake on the sender's server. Defaults follow EssentialsX. Empty outgoing/incoming = vanilla wording. */
    public static class Msg {
        public boolean enabled = true;
        public int replyPercent = 70;
        public int[] replyDelaySeconds = {4, 18};
        public String outgoing = "&6[&cme &6-> &c{TARGET}&6] &r{MESSAGE}";
        public String incoming = "&6[&c{SENDER} &6-> &cme&6] &r{MESSAGE}";
        public List<String> replies = new ArrayList<>(List.of("hey", "yo", "sup", "hm?", "whats up", "lol", "idk", "one sec", "brb", "yeah?", "sorry im busy rn", "what"));
        public String tpaSent = "&6Request sent to &c{TARGET}&6.";
        public String tpaCancelHint = "&6To cancel this request, type &c/tpacancel&6.";
        public int tpaTimeoutSeconds = 120;
        public String tpaTimeout = "&4Teleport request has timed out.";
        public int tpaDenyPercent = 0;
        public String tpaDenied = "&c{TARGET} &6denied your teleport request.";
    }

    /** Some names are regulars: online in the same daily window (about 1-4h, shifting a bit each day). */
    public static class Regulars {
        public boolean enabled = true;
        public int percent = 45;
        public int hoursMin = 1;
        public int hoursMax = 4;
    }

    /** Fakes now and then go AFK: no chat, moves or votes until they are back. */
    public static class Afk {
        public boolean enabled = true;
        public int[] everySeconds = {300, 900};
        public int[] durationSeconds = {60, 600};
        public int maxPercent = 25;     // never more than this share of fakes AFK at once
        public String msgNotice = "&7{TARGET} is currently AFK.";
    }

    /** Join history (history.json): familiar names keep coming back, new ones appear gradually. */
    public static class History {
        public boolean enabled = true;
        public int startNames = 40;     // any name may join until this many have been seen
        public int newPerDay = 5;       // after that, at most this many never-seen names per day
        public int newChancePercent = 15;
        public boolean keepIdentity = true;   // same rank, flag and personality every visit
        public int friendPercent = 25;        // a join is followed by that fake's friend
    }

    /** AI replies from any OpenAI-compatible API; scripted replies are used when off, over limit or failing. */
    public static class Ai {
        public boolean enabled = false;
        public String url = "https://api.groq.com/openai/v1/chat/completions";
        public String apiKey = "";
        public String model = "openai/gpt-oss-20b";
        public String reasoningEffort = "low";  // "" = don't send it (for non-reasoning models)
        public int maxTokens = 400;
        public int maxPerMinute = 8;
        public int maxPerDay = 800;
        public int historyLines = 8;            // recent chat sent as context
        public int timeoutSeconds = 8;
        public int unpromptedPercent = 15;      // chance to answer a line that matched no keyword
        public int ambientPercent = 35;         // ambient lines written by AI
        public int rephrasePercent = 60;        // greetings, welcomes and reactions reworded by AI
        public boolean shareChatContext = true; // false: recent chat is not sent along with replies (only the message being answered)
        public String optOutCommand = "aioptout"; // players run this to keep their chat away from AI providers ("" = no command)
        public boolean director = true;         // AI picks what idle NPCs do
        public int directorEverySeconds = 90;
        /** Tried in order; only entries with a key are used. The single apiKey above, if set, goes first. */
        public List<Provider> providers = new ArrayList<>(List.of(
                new Provider("groq", "openai", "https://api.groq.com/openai/v1/chat/completions", "openai/gpt-oss-20b", "low"),
                new Provider("gemini", "openai", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", "gemini-flash-latest", ""),
                new Provider("openrouter", "openai", "https://openrouter.ai/api/v1/chat/completions", "openrouter/free", ""),
                new Provider("openai-codex", "responses", "https://api.openai.com/v1/responses", "gpt-6-luna", "low"),
                new Provider("claude", "anthropic", "https://api.anthropic.com/v1/messages", "claude-haiku-5-5", ""),
                new Provider("ollama", "openai", "http://localhost:11434/v1/chat/completions", "llama3.2", "")));
    }

    public static class Provider {
        public String name = "custom";
        public String type = "openai";          // openai (chat completions), responses (OpenAI/Codex) or anthropic
        public String url = "";
        public String apiKey = "";              // any text for a local Ollama
        public String model = "";
        public String reasoningEffort = "";
        public int maxPerMinute = 8;
        public int maxPerDay = 800;
        public Provider() { }
        Provider(String name, String type, String url, String model, String reasoningEffort) {
            this.name = name; this.type = type; this.url = url; this.model = model; this.reasoningEffort = reasoningEffort;
        }
    }

    /** Appends preset ranks that don't exist yet. Weight 0: no fake gets one until you raise it. Lower sortKey = higher in tab. */
    void addPresets() {
        if (!addRankPresets) return;
        addRankPresets = false;
        String[][] presets = {{"owner", "&4[Owner] ", "010"}, {"coowner", "&4[Co-Owner] ", "020"}, {"admin", "&c[Admin] ", "030"},
                {"mod", "&2[Mod] ", "040"}, {"helper", "&3[Helper] ", "050"}, {"builder", "&e[Builder] ", "060"},
                {"mvp", "&b[MVP] ", "100"}, {"vipplus", "&a[VIP+] ", "110"}, {"vip", "&a[VIP] ", "120"}};
        for (String[] p : presets)
            if (ranks.stream().noneMatch(r -> r.name.equalsIgnoreCase(p[0]))) ranks.add(new Rank(p[0], p[1], p[2], 0));
    }

    public static class ServerProfile {
        public int min = -1, max = -1;   // -1 = use the global value
        public double[] curve = null;    // 24 numbers, null = global curve
    }
    /** Menu actions are checked on the proxy when enforceMenu is on: fakeplayers.menu.<action> (rank, skin, say, add, remove, ctl.<key> ...); fakeplayers.admin allows all. */
    public static class Perms {
        public boolean enforceMenu = false;
    }
    /** Copies prefix, suffix and (optionally) weight of LuckPerms groups onto fake ranks that set lpGroup. */
    public static class LuckPerms {
        public boolean enabled = false;
        public int syncSeconds = 300;
        public boolean sortFromWeight = false;  // sortKey = 999 - group weight
    }
    /** Fakes leave in a wave when a backend stops answering and rejoin in a wave when it is back. */
    public static class Restarts {
        public boolean autoDetect = true;
        public int checkSeconds = 10;
        public int[] leaveWaveSeconds = {2, 25};
        public int[] rejoinWaveSeconds = {15, 120};
        public int simulateSeconds = 90;
    }

    public Config() {
        servers.put("lobby", 50);
        servers.put("smp", 20);
        servers.put("vanilla", 15);
        servers.put("skyblock", 15);
        Rank def = new Rank("default", "", "900", 100);
        def.suffix = " ";
        ranks.add(def);
        personalities.add(new Personality("casual", 40, 12, true, false, false, false, 8, 18, "lol", "bro", "xd", "ngl", "tbh"));
        personalities.add(new Personality("proper", 20, 8, false, true, true, false, 1, 0));
        personalities.add(new Personality("hype", 15, 16, false, false, false, true, 4, 20, "lets go", "fr", "omg"));
        personalities.add(new Personality("quiet", 15, 2, true, false, false, false, 5, 0));
        personalities.add(new Personality("newbie", 10, 9, true, false, false, false, 14, 25, "idk", "??", "lol"));
    }
}
