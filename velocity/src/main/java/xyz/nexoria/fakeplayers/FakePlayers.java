package xyz.nexoria.fakeplayers;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.google.inject.Inject;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.player.TabListEntry;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.util.GameProfile;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.permission.Tristate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.slf4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Plugin(id = "fakeplayers", name = "FakePlayers", version = "3.0.2", authors = {"Willem"},
        dependencies = {@Dependency(id = "tab", optional = true), @Dependency(id = "luckperms", optional = true)})
public class FakePlayers {
    final Population population;
    final TabList tabList;
    final TabPlaceholders tabPlaceholders;
    final Messaging messaging;
    final Chat chat;
    final Editor editor;
    final Discord discord;
    final Storage storage;
    final Commands commands;
    final JoinHistory history;
    final Ai ai;
    final Director director;
    final Lang lang;
    final LuckPermsSync luckperms;

    static final MinecraftChannelIdentifier CHANNEL = MinecraftChannelIdentifier.create("fakeplayers", "main");

    final ProxyServer proxy;
    final Logger logger;
    final Path dir;
    final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    volatile Config cfg = new Config();
    Skins skins;
    final List<Fake> fakes = new CopyOnWriteArrayList<>();
    final Set<String> pending = ConcurrentHashMap.newKeySet();
    volatile boolean paused;
    volatile int noise;

    @Inject
    public FakePlayers(ProxyServer proxy, Logger logger, @DataDirectory Path dir) {
        this.proxy = proxy; this.logger = logger; this.dir = dir;
        // after the fields above: each part copies them when constructed
        population = new Population(this);
        tabList = new TabList(this);
        tabPlaceholders = new TabPlaceholders(this);
        messaging = new Messaging(this);
        chat = new Chat(this);
        editor = new Editor(this);
        discord = new Discord(this);
        storage = new Storage(this);
        commands = new Commands(this);
        history = new JoinHistory(this);
        ai = new Ai(this);
        director = new Director(this);
        lang = new Lang(this);
        luckperms = new LuckPermsSync(this);
    }

    // ---------------------------------------------------------------- lifecycle

    @Subscribe
    public void onInit(ProxyInitializeEvent e) {
        proxy.getChannelRegistrar().register(CHANNEL);
        for (Object l : new Object[]{tabList, messaging, chat}) proxy.getEventManager().register(this, l);
        storage.load();
        history.load();
        ai.loadOptOut();
        population.loadMaintenance();
        proxy.getScheduler().buildTask(this, history::save).delay(60, TimeUnit.SECONDS).repeat(60, TimeUnit.SECONDS).schedule();
        skins = new Skins(dir);
        proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder("fakeplayers").aliases("fp").build(), commands.new Cmd());
        if (cfg.ai.optOutCommand != null && !cfg.ai.optOutCommand.isBlank())
            proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder(cfg.ai.optOutCommand).build(), commands.new OptOutCmd());
        if (cfg.commands.glist) {
            proxy.getCommandManager().unregister("glist");
            proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder("glist").build(), commands.new GlistCmd());
        }
        if (cfg.commands.server) {
            proxy.getCommandManager().unregister("server");
            proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder("server").build(), commands.new ServerCmd());
        }
        logger.info("FakePlayers: {} names in pool, glist override={}, server override={}, debug={}", population.names.size(), cfg.commands.glist, cfg.commands.server, cfg.debug);

        int start = Math.min(population.target(), population.names.size());
        for (int i = 0; i < start; i++) population.addFake(null, true);

        proxy.getScheduler().buildTask(this, population::tick).delay(cfg.tickSeconds, TimeUnit.SECONDS).repeat(cfg.tickSeconds, TimeUnit.SECONDS).schedule();
        proxy.getScheduler().buildTask(this, tabList::keepAlive).delay(2, TimeUnit.SECONDS).repeat(2, TimeUnit.SECONDS).schedule();
        proxy.getScheduler().buildTask(this, messaging::broadcastState).delay(5, TimeUnit.SECONDS).repeat(5, TimeUnit.SECONDS).schedule();
        chat.scheduleAmbient();
        chat.scheduleEvents();
        chat.scheduleVotes();
        chat.scheduleAfk();
        director.schedule();
        tabPlaceholders.scheduleTabHook(0);
        luckperms.schedule(15);
        proxy.getScheduler().buildTask(this, population::checkServers).delay(30, TimeUnit.SECONDS).repeat(Math.max(5, cfg.restarts.checkSeconds), TimeUnit.SECONDS).schedule();
        proxy.getScheduler().buildTask(this, discord::updateDiscord).delay(20, TimeUnit.SECONDS).repeat(60, TimeUnit.SECONDS).schedule();
        logger.info("FakePlayers started");
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent e) {
        for (Fake f : fakes) history.left(f);
        history.save();
    }

    // LAST so MiniMOTD and other MOTD plugins can't overwrite the fake count afterwards
    @Subscribe(order = PostOrder.LAST)
    public void onPing(ProxyPingEvent e) {
        if (!cfg.updatePingCount) return;
        ServerPing.Builder b = e.getPing().asBuilder();
        b.onlinePlayers(proxy.getPlayerCount() + fakes.size());
        List<ServerPing.SamplePlayer> sample = new ArrayList<>();
        for (Fake f : fakes) {
            if (sample.size() >= cfg.sampleSize) break;
            sample.add(new ServerPing.SamplePlayer(f.name, f.id));
        }
        b.clearSamplePlayers().samplePlayers(sample.toArray(new ServerPing.SamplePlayer[0]));
        e.setPing(b.build());
    }

    // ---------------------------------------------------------------- auth

    boolean isAuth(String server) {
        if (server == null) return false;
        for (String a : cfg.authServers) if (a.equalsIgnoreCase(server)) return true;
        return false;
    }

    String serverOf(Player p) {
        return p.getCurrentServer().map(s -> s.getServerInfo().getName()).orElse(null);
    }

    // ---------------------------------------------------------------- config

    void dbg(String f, Object... a) {
        if (cfg.debug) logger.info("[debug] " + String.format(f, a));
    }

    int rnd(int a, int b) { return b <= a ? a : ThreadLocalRandom.current().nextInt(a, b + 1); }
    int range(int[] r) { return r == null || r.length == 0 ? 1 : rnd(r[0], r[r.length - 1]); }
}
