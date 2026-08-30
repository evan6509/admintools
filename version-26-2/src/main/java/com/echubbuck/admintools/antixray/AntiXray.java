package com.echubbuck.admintools.antixray;

import com.echubbuck.admintools.antixray.config.Config;
import com.echubbuck.admintools.antixray.util.Platform;
import net.minecraft.server.level.ServerPlayer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;

public abstract class AntiXray {
    public static final String MOD_ID = "antixray";
    public static final Logger LOGGER = LogManager.getLogger();
    public static AntiXray INSTANCE;

    public AntiXray(Platform platform) {
        INSTANCE = this;
        if (!Config.loadConfig(getConfigDirectory().resolve(getConfigFileName()))) {
            throw new IllegalStateException("Unable to initialize the integrated anti-xray configuration");
        }
        LOGGER.info("Successfully initialized integrated {} for {}", MOD_ID, platform.name().toLowerCase());
    }

    public abstract Path getConfigDirectory();

    public abstract String getConfigFileName();

    public abstract boolean hasBypassPermission(ServerPlayer player);
}
