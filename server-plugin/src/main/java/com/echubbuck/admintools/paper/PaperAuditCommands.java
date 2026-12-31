package com.echubbuck.admintools.paper;

import com.echubbuck.admintools.common.ItemAction;
import com.echubbuck.admintools.common.ItemMovementEvent;
import com.echubbuck.admintools.common.PermissionNodes;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class PaperAuditCommands {
    private static final int PAGE_SIZE = 10;
    private final PaperAdminToolsPlugin plugin;

    public PaperAuditCommands(PaperAdminToolsPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean execute(CommandSender sender, String command, String[] args) {
        return switch (command.toLowerCase(Locale.ROOT)) {
            case "itemtrace" -> itemTrace(sender, args);
            case "adminitem" -> adminItem(sender, args);
            case "containertrace" -> plugin.permissions().canUse(sender, PermissionNodes.CONTAINERTRACE)
                    ? plugin.containerAuditor().trace(sender, args) : denied(sender);
            default -> false;
        };
    }

    public List<String> complete(String command, String[] args) {
        List<String> out = new ArrayList<>();
        if (command.equals("adminitem")) {
            if (args.length == 1) out.addAll(List.of("give", "remove"));
            if (args.length == 2) Bukkit.getOnlinePlayers().forEach(player -> out.add(player.getName()));
            if (args.length == 3) {
                for (Material material : Material.values()) {
                    if (!material.isLegacy() && material.isItem()) out.add(material.getKey().toString());
                }
            }
        } else if (command.equals("containertrace") && args.length == 4) {
            Bukkit.getWorlds().forEach(world -> out.add(world.getName()));
        }
        return out;
    }

    private boolean itemTrace(CommandSender sender, String[] args) {
        if (!plugin.permissions().canUse(sender, PermissionNodes.ITEMTRACE)) return denied(sender);
        if (args.length < 1 || args.length > 2) return false;
        String uid;
        int page = 1;
        try {
            uid = UUID.fromString(args[0]).toString();
            if (args.length == 2) page = Integer.parseInt(args[1]);
            if (page < 1 || page > 100) throw new IllegalArgumentException("page out of range");
        } catch (IllegalArgumentException exception) {
            return fail(sender, "Invalid UUID or page number (1-100).");
        }
        int requested = page;
        var ledger = plugin.ledger();
        ledger.query(() -> ledger.trace(uid, requested, PAGE_SIZE), trace -> plugin.platform().reply(sender, () -> {
            if (plugin.permissions().canUse(sender, PermissionNodes.ITEMTRACE)) history(sender, uid, requested, trace);
        }));
        return true;
    }

    private boolean history(CommandSender sender, String uid, int page,
                            com.echubbuck.admintools.common.ItemLedger.Trace trace) {
        if (trace == null) return fail(sender, "History unavailable. Try again later.");
        var entry = trace.entry();
        var history = trace.history();
        var time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        if (entry == null && history.total() == 0 && trace.alerts() == 0) return fail(sender, "No identity found for " + uid + ".");
        sender.sendMessage("--- Item Trace: " + uid + " ---");
        if (entry == null) sender.sendMessage("Archived history. Metadata unavailable.");
        else {
            sender.sendMessage("Item: " + entry.itemId + " (" + entry.count + ")");
            sender.sendMessage("Created: " + time.format(new Date(entry.creationTime))
                    + " via " + entry.creationSource);
            sender.sendMessage("Owner: " + entry.currentOwner + " @ " + entry.currentLocation);
            sender.sendMessage("Status: " + entry.status);
        }
        int pages = Math.max(1, (history.total() + PAGE_SIZE - 1) / PAGE_SIZE);
        sender.sendMessage("History page " + page + "/" + pages + " (" + history.total() + " events)");
        for (ItemMovementEvent event : history.events()) {
            sender.sendMessage(time.format(new Date(event.timestamp())) + " " + event.action()
                    + " x" + event.count() + " " + value(event.from()) + " -> " + value(event.to()));
        }
        sender.sendMessage("Duplicate alerts: " + trace.alerts());
        return true;
    }

    private boolean adminItem(CommandSender sender, String[] args) {
        if (args.length < 3 || args.length > 4) return false;
        boolean give = args[0].equalsIgnoreCase("give");
        boolean remove = args[0].equalsIgnoreCase("remove");
        if (!give && !remove) return false;
        String permission = give ? PermissionNodes.ADMINITEM_GIVE : PermissionNodes.ADMINITEM_REMOVE;
        if (!plugin.permissions().canUse(sender, permission)) return denied(sender);
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) return fail(sender, "That player is not online.");
        Material material = Material.matchMaterial(args[2]);
        if (material == null || material.isAir() || !material.isItem()) return fail(sender, "Unknown item: " + args[2]);
        int count;
        try {
            count = args.length == 4 ? Integer.parseInt(args[3]) : 1;
            if (count < 1 || count > 99) throw new NumberFormatException();
        } catch (NumberFormatException exception) {
            return fail(sender, "Count must be a number from 1 to 99.");
        }
        Platform platform = plugin.platform();
        if (sender instanceof Player) {
            if (!platform.live(target)) return fail(sender, "Target must be live in your region.");
            mutate(sender, target, material, count, give);
        } else {
            platform.player(target, () -> mutate(sender, target, material, count, give), () -> {});
        }
        return true;
    }

    private void mutate(CommandSender sender, Player target, Material material, int count, boolean give) {
        String itemId = material.getKey().toString();
        String actor = sender.getName();
        var tracker = plugin.itemTracker();
        int moved;
        synchronized (tracker) {
            if (!plugin.platform().live(target)) return;
            tracker.observe(target);
            moved = give ? give(target, new ItemStack(material), count) : remove(target, material, count);
            if (moved > 0) {
                tracker.noteAdminAction(target, itemId, give ? ItemAction.ADMIN_GIVE : ItemAction.ADMIN_REMOVE, actor);
                tracker.observe(target);
            }
        }
        plugin.actionLogger().log(actor, give ? "ADMIN_ITEM_GIVE" : "ADMIN_ITEM_REMOVE", target.getName(),
                moved + "/" + count + "x " + itemId);
        sender.sendMessage((give ? "Gave " : "Removed ") + moved + "/" + count + "x " + itemId
                + (give ? " to " : " from ") + target.getName() + ".");
    }

    static int give(Player player, ItemStack template, int count) {
        var inventory = player.getInventory();
        int remaining = count;
        int limit = Math.min(inventory.getMaxStackSize(), template.getMaxStackSize());
        for (int pass = 0; pass < 2; pass++) {
            for (int slot = 0; slot < 36 && remaining > 0; slot++) {
                ItemStack existing = inventory.getItem(slot);
                boolean empty = existing == null || existing.getType() == Material.AIR;
                if (pass == 0 ? empty || !template.isSimilar(existing) : !empty) continue;
                int before = empty ? 0 : existing.getAmount();
                int put = Math.min(remaining, limit - before);
                if (put <= 0) continue;
                ItemStack stack = template.clone();
                stack.setAmount(before + put);
                inventory.setItem(slot, stack);
                remaining -= put;
            }
        }
        return count - remaining;
    }

    static int remove(Player player, Material type, int count) {
        var inventory = player.getInventory();
        int remaining = count;
        for (int slot = 0; slot < 36 && remaining > 0; slot++) {
            ItemStack item = inventory.getItem(slot);
            if (item == null || item.getType() != type) continue;
            int take = Math.min(remaining, item.getAmount());
            ItemStack after = item.clone();
            after.setAmount(item.getAmount() - take);
            inventory.setItem(slot, after.getAmount() == 0 ? null : after);
            remaining -= take;
        }
        return count - remaining;
    }

    private static String value(String value) { return value == null ? "-" : value; }

    private static boolean denied(CommandSender sender) {
        return fail(sender, "You do not have permission to use that command.");
    }

    private static boolean fail(CommandSender sender, String message) {
        sender.sendMessage(message);
        return true;
    }

}
