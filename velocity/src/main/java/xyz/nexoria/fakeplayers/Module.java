package xyz.nexoria.fakeplayers;

import com.google.gson.Gson;
import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.util.List;

/** Shared handles for the plugin's parts. */
abstract class Module {
    static final LegacyComponentSerializer LEGACY_HEX = LegacyComponentSerializer.builder().character('&').hexColors().build();
    final FakePlayers core;
    final ProxyServer proxy;
    final Logger logger;
    final Path dir;
    final Gson gson;
    final List<Fake> fakes;

    Module(FakePlayers core) {
        this.core = core; this.proxy = core.proxy; this.logger = core.logger; this.dir = core.dir; this.gson = core.gson; this.fakes = core.fakes;
    }
}
