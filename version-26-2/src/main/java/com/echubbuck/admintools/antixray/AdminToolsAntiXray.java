package com.echubbuck.admintools.antixray;

import com.echubbuck.admintools.AdminToolsMod;
import com.echubbuck.admintools.common.PermissionNodes;
import com.echubbuck.admintools.antixray.util.Platform;
import com.echubbuck.admintools.antixray.config.Config;
import com.echubbuck.admintools.antixray.config.WorldConfig;
import com.echubbuck.admintools.antixray.interfaces.ILevel;
import com.echubbuck.admintools.antixray.util.controller.ChunkPacketBlockController;
import com.moandjiezana.toml.Toml;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;

/** AdminTools platform bridge for the integrated AntiXray engine. */
public final class AdminToolsAntiXray extends AntiXray {
    public AdminToolsAntiXray() {
        super(Platform.FABRIC);
    }

    @Override
    public Path getConfigDirectory() {
        return Path.of("config", "admintools");
    }

    @Override
    public String getConfigFileName() {
        return "antixray.toml";
    }

    @Override
    public boolean hasBypassPermission(ServerPlayer player) {
        return AdminToolsMod.getPermissionManager().hasPermission(
                player.getUUID(), PermissionNodes.ANTIXRAY_BYPASS);
    }

    /**
     * Reloads the TOML and replaces each live world's packet controller. Every controller is built
     * before any is replaced, so an invalid file leaves all dimensions on their previous settings.
     */
    public boolean reload(MinecraftServer server) {
        Path path = getConfigDirectory().resolve(getConfigFileName());
        Toml loaded;
        Map<ILevel, ChunkPacketBlockController> controllers = new IdentityHashMap<>();
        try {
            loaded = Config.read(path);
            for (ServerLevel level : server.getAllLevels()) {
                WorldConfig config = new WorldConfig(level.dimension().identifier(), loaded);
                controllers.put((ILevel) level, config.createChunkPacketBlockController(level));
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Kept the previous anti-xray settings; {} is invalid: {}", path, e.getMessage(), e);
            return false;
        }
        Config.toml = loaded;
        controllers.forEach(ILevel::setChunkPacketBlockController);
        return true;
    }
}
