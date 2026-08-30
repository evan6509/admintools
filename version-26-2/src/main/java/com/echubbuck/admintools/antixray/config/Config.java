package com.echubbuck.admintools.antixray.config;

import com.moandjiezana.toml.Toml;
import com.echubbuck.admintools.antixray.AntiXray;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

public class Config {
    public static Toml toml;

    public static boolean loadConfig(Path path) {
        try {
            if (Files.notExists(path)) {
                Files.createDirectories(path.getParent());
                Files.copy(Objects.requireNonNull(Config.class.getResourceAsStream("/" + AntiXray.INSTANCE.getConfigFileName())), path);
            }
            Toml loaded = new Toml().read(Files.newInputStream(path));
            toml = loaded;
            return true;
        } catch (Exception e) {
            AntiXray.LOGGER.error("Failed to load anti-xray config from {}", path, e);
            return false;
        }
    }
}
