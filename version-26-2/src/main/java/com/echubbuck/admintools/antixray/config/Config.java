package com.echubbuck.admintools.antixray.config;

import com.moandjiezana.toml.Toml;
import com.echubbuck.admintools.antixray.AntiXray;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

public class Config {
    public static volatile Toml toml;

    /**
     * Reads and validates the file, creating it from the packaged defaults if it is missing.
     * The caller decides when to publish the result in {@link #toml}.
     *
     * @throws IllegalStateException if the file is not valid TOML
     * @throws IllegalArgumentException if a setting has the wrong type
     */
    public static Toml read(Path path) throws IOException {
        if (Files.notExists(path)) {
            Files.createDirectories(path.getParent());
            try (InputStream defaults = Objects.requireNonNull(
                    Config.class.getResourceAsStream("/" + AntiXray.INSTANCE.getConfigFileName()))) {
                Files.copy(defaults, path);
            }
        }
        Toml loaded;
        try (InputStream input = Files.newInputStream(path)) {
            loaded = new Toml().read(input);
        }
        List<String> problems = ConfigValidator.problems(loaded);
        if (!problems.isEmpty()) throw new IllegalArgumentException(String.join("; ", problems));
        return loaded;
    }
}
