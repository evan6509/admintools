package com.echubbuck.admintools.antixray.config;

import com.moandjiezana.toml.Toml;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Finds settings whose value has the wrong type, which toml4j reports only when they are read. */
public final class ConfigValidator {
    private static final Predicate<Object> BOOLEAN = Boolean.class::isInstance;
    private static final Predicate<Object> INTEGER =
            value -> value instanceof Long number && number == number.intValue();
    private static final Predicate<Object> STRINGS =
            value -> value instanceof List<?> list && list.stream().allMatch(String.class::isInstance);

    private record Setting(Predicate<Object> valid, String expected) {}

    private static final Setting FLAG = new Setting(BOOLEAN, "true or false");
    private static final Setting NUMBER = new Setting(INTEGER, "a whole number");
    private static final Setting BLOCKS = new Setting(STRINGS, "a list of quoted block names");
    private static final Map<String, Setting> SETTINGS = Map.of(
            "enabled", FLAG,
            "usePermission", FLAG,
            "lavaObscures", FLAG,
            "engineMode", NUMBER,
            "maxBlockHeight", NUMBER,
            "updateRadius", NUMBER,
            "hiddenBlocks", BLOCKS,
            "replacementBlocks", BLOCKS);

    private ConfigValidator() {}

    /** Describes every invalid setting, in the defaults and in each dimension's table. */
    public static List<String> problems(Toml toml) {
        List<String> problems = new ArrayList<>();
        check("", toml, problems);
        for (Map.Entry<String, Object> entry : toml.entrySet()) {
            if (entry.getValue() instanceof Toml dimension && !SETTINGS.containsKey(entry.getKey())) {
                check("[" + entry.getKey() + "] ", dimension, problems);
            }
        }
        problems.sort(null);
        return problems;
    }

    private static void check(String prefix, Toml table, List<String> problems) {
        for (Map.Entry<String, Object> entry : table.entrySet()) {
            Setting setting = SETTINGS.get(entry.getKey());
            if (setting != null && !setting.valid().test(entry.getValue())) {
                problems.add(prefix + entry.getKey() + " must be " + setting.expected());
            } else if (setting == NUMBER) {
                long value = (Long) entry.getValue();
                boolean invalid = switch (entry.getKey()) {
                    case "engineMode" -> value < 1 || value > 3;
                    case "maxBlockHeight" -> value < -32768 || value > 32768;
                    case "updateRadius" -> value < 0 || value > 4;
                    default -> false;
                };
                if (invalid) problems.add(prefix + entry.getKey() + " outside supported range: " + value);
            }
        }
    }
}
