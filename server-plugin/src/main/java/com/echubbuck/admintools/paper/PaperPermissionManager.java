package com.echubbuck.admintools.paper;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** A failed grant write must never change effective permissions, even briefly. */
public final class PaperPermissionManager {
    private final Path path;
    private volatile Map<UUID, Set<String>> grants = Map.of();
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();

    PaperPermissionManager(Path path) {
        this.path = path;
        if (!load()) throw new IllegalStateException("Cannot initialize " + path);
    }

    synchronized boolean load() {
        Path source = Files.exists(path) ? path : path.resolveSibling("roles.json");
        try {
            Map<UUID, Set<String>> loaded = new HashMap<>();
            if (Files.exists(source)) {
                JsonObject root = gson.fromJson(Files.readString(source), JsonObject.class);
                for (var entry : root.getAsJsonObject("players").entrySet()) {
                    Set<String> nodes = new TreeSet<>();
                    for (var value : entry.getValue().getAsJsonArray()) {
                        if (!value.getAsJsonPrimitive().isString()) throw new IOException("Invalid permission");
                        nodes.add(value.getAsString());
                    }
                    loaded.put(UUID.fromString(entry.getKey()), Set.copyOf(nodes));
                }
            }
            if (!Files.exists(path)) save(loaded);
            grants = Map.copyOf(loaded);
            return true;
        } catch (Exception e) {
            System.err.println("[AdminTools] Failed to load permissions: " + e.getMessage());
            return false;
        }
    }

    boolean canUse(CommandSender sender, String node) {
        if (sender instanceof ConsoleCommandSender || sender.isOp()) return true;
        if (!(sender instanceof Player player)) return false;
        Set<String> nodes = grants.getOrDefault(player.getUniqueId(), Set.of());
        if (player.hasPermission(node) || nodes.contains("*") || nodes.contains(node)) return true;
        for (int i = node.lastIndexOf('.'); i > 0; i = node.lastIndexOf('.', i - 1)) {
            String wildcard = node.substring(0, i) + ".*";
            if (nodes.contains(wildcard) || player.hasPermission(wildcard)) return true;
        }
        return false;
    }

    synchronized boolean change(UUID player, String node, boolean grant) throws IOException {
        var next = new HashMap<>(grants);
        var nodes = permissionsFor(player);
        if (!(grant ? nodes.add(node) : nodes.remove(node))) return false;
        if (nodes.isEmpty()) next.remove(player);
        else next.put(player, Set.copyOf(nodes));
        save(next);
        grants = Map.copyOf(next);
        return true;
    }

    Set<String> permissionsFor(UUID player) {
        return new TreeSet<>(grants.getOrDefault(player, Set.of()));
    }

    private void save(Map<UUID, Set<String>> values) throws IOException {
        AtomicFile.write(path, gson.toJson(Map.of("players", values)));
    }
}
