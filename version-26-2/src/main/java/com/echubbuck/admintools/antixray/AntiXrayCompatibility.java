package com.echubbuck.admintools.antixray;

import net.fabricmc.loader.api.FabricLoader;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/** Decides whether the integrated engine may hook the game beside the other installed mods. */
public final class AntiXrayCompatibility {
    /** Mods that rewrite the same outgoing chunks; running two such engines breaks chunk delivery. */
    private static final List<String> CONFLICTING_MODS = List.of("blindstone", "antixray");

    private AntiXrayCompatibility() {}

    public static Optional<String> conflictingMod(Predicate<String> isLoaded) {
        return CONFLICTING_MODS.stream().filter(isLoaded).findFirst();
    }

    /** The installed mod that replaces the integrated engine, if any. */
    public static Optional<String> conflict() {
        return conflictingMod(FabricLoader.getInstance()::isModLoaded);
    }

    public static boolean active() {
        return conflict().isEmpty();
    }
}
