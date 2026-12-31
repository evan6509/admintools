package com.echubbuck.admintools.common;

import com.google.gson.*;

import java.nio.file.*;
import java.util.*;

public class GrantStore {
    private static final Path DEFAULT_CONFIG_PATH = Path.of("config", "admintools", "permissions.json");
    private static final Path DEFAULT_LEGACY_CONFIG_PATH = Path.of("config", "admintools", "roles.json");

    private volatile Map<UUID, Set<String>> playerPermissions = Map.of();
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final Path configPath;
    private final Path legacyConfigPath;

    public GrantStore() {
        this(DEFAULT_CONFIG_PATH, DEFAULT_LEGACY_CONFIG_PATH);
    }

    /** Test/migration hook for redirecting permission persistence. */
    public GrantStore(Path configPath, Path legacyConfigPath) {
        this.configPath = configPath;
        this.legacyConfigPath = legacyConfigPath;
        if (!load()) throw new IllegalStateException("Invalid permissions: " + configPath);
    }

    public synchronized boolean load() {
        Path source = Files.exists(configPath) ? configPath : legacyConfigPath;
        try {
            Map<UUID, Set<String>> loaded = new HashMap<>();
            if (Files.exists(source)) {
                String json = Files.readString(source);
                JsonObject root = gson.fromJson(json, JsonObject.class);
                for (var entry : root.getAsJsonObject("players").entrySet()) {
                    Set<String> nodes = new TreeSet<>();
                    for (var value : entry.getValue().getAsJsonArray()) {
                        if (!value.getAsJsonPrimitive().isString()) throw new JsonParseException("Invalid grant");
                        nodes.add(value.getAsString());
                    }
                    loaded.put(UUID.fromString(entry.getKey()), Set.copyOf(nodes));
                }
            }
            if (!Files.exists(configPath)) save(loaded);
            playerPermissions = Map.copyOf(loaded);
            return true;
        } catch (Exception e) {
            System.err.println("[AdminTools] Failed to load permissions config: " + e.getMessage());
            return false;
        }
    }

    public boolean hasPermission(UUID playerUuid, String node) {
        Set<String> perms = playerPermissions.get(playerUuid);
        if (perms == null) return false;
        if (perms.contains("*") || perms.contains("admintools.*") || perms.contains(node)) return true;
        int separator = node.lastIndexOf('.');
        while (separator > "admintools".length()) {
            if (perms.contains(node.substring(0, separator) + ".*")) return true;
            separator = node.lastIndexOf('.', separator - 1);
        }
        return false;
    }

    public boolean grant(UUID player, String node) { return change(player, node, true); }
    public boolean remove(UUID player, String node) { return change(player, node, false); }

    private synchronized boolean change(UUID player, String node, boolean grant) {
        var next = new HashMap<>(playerPermissions);
        var nodes = new TreeSet<>(next.getOrDefault(player, Set.of()));
        if (!(grant ? nodes.add(node) : nodes.remove(node))) return false;
        if (nodes.isEmpty()) next.remove(player);
        else next.put(player, Set.copyOf(nodes));
        save(next);
        playerPermissions = Map.copyOf(next);
        return true;
    }

    public Set<String> permissionsFor(UUID playerUuid) {
        Set<String> permissions = playerPermissions.get(playerUuid);
        return permissions == null ? Set.of() : new TreeSet<>(permissions);
    }

    private void save(Map<UUID, Set<String>> values) {
        try {
            Files.createDirectories(configPath.getParent());
            JsonObject root = new JsonObject();
            JsonObject playersJson = new JsonObject();
            values.forEach((uuid, perms) -> {
                JsonArray arr = new JsonArray();
                new TreeSet<>(perms).forEach(arr::add);
                playersJson.add(uuid.toString(), arr);
            });
            root.add("players", playersJson);
            Path temporary = configPath.resolveSibling(configPath.getFileName() + ".tmp");
            Files.writeString(temporary, gson.toJson(root));
            try {
                Files.move(temporary, configPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, configPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            throw new IllegalStateException("Cannot save " + configPath, e);
        }
    }
}
