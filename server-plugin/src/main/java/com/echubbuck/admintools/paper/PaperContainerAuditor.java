package com.echubbuck.admintools.paper;

import com.echubbuck.admintools.common.AuditFiles;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import com.echubbuck.admintools.common.PermissionNodes;
import org.bukkit.event.EventPriority;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.ShulkerBox;
import org.bukkit.block.Barrel;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Shared-session audit for chest, barrel, and shulker-box inventories. */
public final class PaperContainerAuditor implements Listener {
    private static final Path LOG_ROOT = Path.of("logs", "admintools", "containers");
    private final PaperAdminToolsPlugin plugin;

    PaperContainerAuditor(PaperAdminToolsPlugin plugin) { this.plugin = plugin; }

    private final Map<String, Session> sessions = new HashMap<>();
    private final Map<UUID, String> viewers = new HashMap<>();
    private boolean enabled = true;

    public synchronized void setEnabled(boolean enabled) {
        if (this.enabled && !enabled) close();
        this.enabled = enabled;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public synchronized void onOpen(InventoryOpenEvent event) {
        if (event.isCancelled() || !enabled || !(event.getPlayer() instanceof Player owner) || !plugin.platform().owns(owner)) return;
        ContainerAddress address = address(event.getInventory());
        if (address == null) return;
        HumanEntity player = event.getPlayer();
        detach(player.getUniqueId());
        viewers.put(player.getUniqueId(), address.id());
        Session session = sessions.get(address.id());
        if (session == null) {
            Map<UUID, String> participants = new LinkedHashMap<>();
            participants.put(player.getUniqueId(), player.getName());
            Set<UUID> active = new HashSet<>();
            active.add(player.getUniqueId());
            sessions.put(address.id(), new Session(address, participants, active,
                    snapshot(event.getInventory()), System.currentTimeMillis()));
        } else {
            session.participants().putIfAbsent(player.getUniqueId(), player.getName());
            session.active().add(player.getUniqueId());
        }
    }

    @EventHandler
    public synchronized void onClose(InventoryCloseEvent event) {
        Session ended = detach(event.getPlayer().getUniqueId());
        if (ended == null) return;
        if (!(event.getPlayer() instanceof Player owner) || !plugin.platform().owns(owner)) return;
        if (!ended.address().equals(address(event.getInventory()))) return;
        finish(ended, snapshot(event.getInventory()));
    }

    @EventHandler
    public synchronized void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        detach(event.getPlayer().getUniqueId());
    }

    // Release bookkeeping before any potentially unsafe world reads.
    private Session detach(UUID player) {
        String key = viewers.remove(player);
        Session session = sessions.get(key);
        if (session == null) return null;
        session.active().remove(player);
        return session.active().isEmpty() ? sessions.remove(key) : null;
    }

    public synchronized void close() {
        // No live inventory can be dereferenced by a global disable or reload.
        sessions.clear();
        viewers.clear();
    }

    public boolean trace(CommandSender sender, String[] args) {
        if (args.length < 3 || args.length > 4) return false;
        int x;
        int y;
        int z;
        try {
            x = Integer.parseInt(args[0]);
            y = Integer.parseInt(args[1]);
            z = Integer.parseInt(args[2]);
        } catch (NumberFormatException exception) {
            return fail(sender, "Coordinates must be integers.");
        }
        World world = args.length == 4 ? Bukkit.getWorld(args[3])
                : sender instanceof org.bukkit.entity.Player player ? player.getWorld() : null;
        if (world == null) return fail(sender, "Specify a valid world when using this command from console.");
        if (x < -29999999 || x > 29999999 || z < -29999999 || z > 29999999
                || y < world.getMinHeight() || y >= world.getMaxHeight()) return fail(sender, "Outside world bounds.");
        var platform = plugin.platform();
        platform.region(world, x, z, () -> {
            if (!platform.owns(world, x, z) || !world.isChunkLoaded(x >> 4, z >> 4)) {
                deliver(sender, List.of("Container region unavailable or unloaded."));
                return;
            }
            Inventory inventory = inventoryAt(world, x, y, z);
            ContainerAddress address = inventory != null ? address(inventory) : null;
            if (address == null) deliver(sender, List.of("No supported container exists there."));
            else plugin.ledger().query(() -> lookup(address), lines -> deliver(sender, lines));
        });
        return true;
    }

    private void deliver(CommandSender sender, List<String> lines) {
        plugin.platform().reply(sender, () -> {
            if (plugin.permissions().canUse(sender, PermissionNodes.CONTAINERTRACE)) {
                if (lines == null) sender.sendMessage("History unavailable. Try again later.");
                else lines.forEach(sender::sendMessage);
            }
        });
    }

    private List<String> lookup(ContainerAddress address) {
        List<AuditEvent> events = read(address, 10);
        List<String> lines = new ArrayList<>();
        lines.add("--- Container Trace: " + address.display() + " ---");
        if (events.isEmpty()) lines.add("No audit sessions have been recorded.");
        var time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        for (AuditEvent event : events.reversed()) {
            lines.add(time.format(new Date(event.closedAt())) + " " + event.players()
                    + " added=" + event.added() + " removed=" + event.removed());
        }
        return lines;
    }

    private void finish(Session session, Map<String, Integer> after) {
        Map<String, Integer> added = new LinkedHashMap<>();
        Map<String, Integer> removed = new LinkedHashMap<>();
        Set<String> items = new HashSet<>(session.baseline().keySet());
        items.addAll(after.keySet());
        for (String item : items) {
            int delta = after.getOrDefault(item, 0) - session.baseline().getOrDefault(item, 0);
            if (delta > 0) added.put(item, delta);
            if (delta < 0) removed.put(item, -delta);
        }
        AuditEvent event = new AuditEvent(session.openedAt(), System.currentTimeMillis(),
                String.join(",", session.participants().values()), session.address().world(),
                session.address().type(), session.address().x(), session.address().y(), session.address().z(),
                added, removed);
        Path path = logPath(session.address());
        try {
            AuditFiles.append(path, event);
        } catch (Exception exception) {
            System.err.println("[AdminTools] Container audit write failed: " + exception.getMessage());
        }
    }

    private List<AuditEvent> read(ContainerAddress address, int limit) {
        return AuditFiles.recent(logPath(address), AuditEvent.class, limit);
    }

    private static Map<String, Integer> snapshot(Inventory inventory) {
        Map<String, Integer> totals = new LinkedHashMap<>();
        for (ItemStack stack : inventory.getStorageContents()) {
            if (stack == null || stack.getType() == org.bukkit.Material.AIR) continue;
            totals.merge(stack.getType().getKey().toString(), stack.getAmount(), Integer::sum);
        }
        return totals;
    }

    private static Inventory inventoryAt(World world, int x, int y, int z) {
        if (world.getBlockAt(x, y, z).getState() instanceof org.bukkit.inventory.InventoryHolder holder) {
            return holder.getInventory();
        }
        return null;
    }

    private ContainerAddress address(Inventory inventory) {
        Location location = inventory.getLocation();
        if (location == null || location.getWorld() == null
                || !plugin.platform().owns(location.getWorld(), location.getBlockX(), location.getBlockZ())) return null;
        // Exclude virtual chest menus and mobile inventories.
        var holder = inventory.getHolder();
        String type;
        if (holder instanceof Chest || holder instanceof DoubleChest) type = "chest";
        else if (holder instanceof Barrel) type = "barrel";
        else if (holder instanceof ShulkerBox) type = "shulker_box";
        else return null;
        return new ContainerAddress(location.getWorld().getName(), type,
                location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    private static Path logPath(ContainerAddress address) {
        return LOG_ROOT.resolve(safe(address.world()))
                .resolve(safe(address.type()) + "_" + address.x() + "_" + address.y() + "_" + address.z() + ".jsonl");
    }

    private static String safe(String value) {
        if (value.equals(".") || value.equals("..")) return "_";
        return value.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static boolean fail(CommandSender sender, String message) {
        sender.sendMessage(message);
        return true;
    }

    private record ContainerAddress(String world, String type, int x, int y, int z) {
        String id() { return world + "|" + type + "|" + x + "," + y + "," + z; }
        String display() { return world + " " + x + " " + y + " " + z; }
    }

    private record Session(ContainerAddress address, Map<UUID, String> participants,
                           Set<UUID> active, Map<String, Integer> baseline, long openedAt) {}

    private record AuditEvent(long openedAt, long closedAt, String players, String world, String containerType,
                              int x, int y, int z, Map<String, Integer> added, Map<String, Integer> removed) {}
}
