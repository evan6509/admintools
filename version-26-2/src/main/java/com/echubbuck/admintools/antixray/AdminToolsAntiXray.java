package com.echubbuck.admintools.antixray;

import com.echubbuck.admintools.AdminToolsMod;
import com.echubbuck.admintools.common.PermissionNodes;
import com.echubbuck.admintools.antixray.util.Platform;
import com.echubbuck.admintools.antixray.config.Config;
import com.echubbuck.admintools.antixray.interfaces.ILevel;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;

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

    /** Reloads the TOML and replaces each live world's packet controller. */
    public boolean reload(MinecraftServer server) {
        if (!Config.loadConfig(getConfigDirectory().resolve(getConfigFileName()))) {
            return false;
        }
        server.getAllLevels().forEach(level -> ((ILevel) level).initValues());
        return true;
    }
}
