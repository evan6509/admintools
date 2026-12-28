package com.echubbuck.admintools.paper;

import com.echubbuck.admintools.common.PermissionNodes;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;


public final class AdminCommandRouter implements CommandExecutor, TabCompleter {
    private final PaperAdminToolsPlugin plugin;

    public AdminCommandRouter(PaperAdminToolsPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command,
                             String label, String[] args) {
        if (sender instanceof Player player && !plugin.platform().live(player)) return true;
        if (!(sender instanceof Player || sender instanceof org.bukkit.command.ConsoleCommandSender)) return denied(sender);
        return switch (command.getName().toLowerCase(Locale.ROOT)) {
            case "invsee" -> invsee(sender, args);
            case "endersee" -> endersee(sender, args);
            case "adminaccess" -> adminAccess(sender, args);
            case "admintools" -> reload(sender, args);
            case "itemtrace", "adminitem", "containertrace" -> plugin.auditCommands().execute(sender, command.getName(), args);
            default -> false;
        };
    }

    private boolean invsee(CommandSender sender, String[] args) {
        if (!(sender instanceof Player admin)) return fail(sender, "This command requires a player.");
        boolean canEdit = plugin.permissions().canUse(sender, PermissionNodes.INVSEE_EDIT);
        if (!plugin.permissions().canUse(sender, PermissionNodes.INVSEE) && !canEdit) return denied(sender);
        if (args.length != 1 && args.length != 2 && args.length != 4) return false;
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) return fail(sender, "That player is not online.");
        boolean edit = args.length >= 2 && args[1].equalsIgnoreCase("edit");
        if (args.length >= 2 && !edit) return false;
        if (edit && !canEdit) return denied(sender);
        if (!plugin.config().getBoolean("enable_inventory_viewer", true)) return fail(sender, "Inventory viewer is disabled.");
        if (args.length == 4) {
            try {
                plugin.inventoryViewer().swap(admin, target, Integer.parseInt(args[2]), Integer.parseInt(args[3]));
            } catch (NumberFormatException invalid) {
                return fail(sender, "Use storage slots 0-35.");
            }
            return true;
        }
        plugin.inventoryViewer().openInventory(admin, target,
                edit || (canEdit && plugin.config().getBoolean("invsee_edit_mode", false)));
        return true;
    }

    private boolean endersee(CommandSender sender, String[] args) {
        if (!(sender instanceof Player admin)) return fail(sender, "This command requires a player.");
        if (!plugin.permissions().canUse(sender, PermissionNodes.ENDERSEE)) return denied(sender);
        if (args.length != 1) return false;
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) return fail(sender, "That player is not online.");
        if (!plugin.config().getBoolean("enable_ender_chest_viewer", true)) return fail(sender, "Ender chest viewer is disabled.");
        plugin.inventoryViewer().openEnderChest(admin, target);
        return true;
    }

    private boolean adminAccess(CommandSender sender, String[] args) {
        if (sender instanceof Player player && !player.isOp()) return denied(sender);
        if (args.length < 2) return false;
        Player target = Bukkit.getPlayerExact(args[1]);
        java.util.UUID id;
        try {
            id = target != null ? target.getUniqueId() : java.util.UUID.fromString(args[1]);
            if (target == null && !id.toString().equalsIgnoreCase(args[1])) throw new IllegalArgumentException();
        } catch (IllegalArgumentException invalid) {
            return fail(sender, "Use an online player name or full UUID.");
        }
        if (args[0].equalsIgnoreCase("list") && args.length == 2) {
            return ok(sender, id + ": " + plugin.permissions().permissionsFor(id));
        }
        boolean grant = args[0].equalsIgnoreCase("grant");
        if (args.length != 3 || (!grant && !args[0].equalsIgnoreCase("remove"))
                || (grant && !PermissionNodes.VALUES.contains(args[2]))) return false;
        try {
            if (!plugin.permissions().change(id, args[2], grant)) return ok(sender, "No change to grants.");
            String action = grant ? "Granted" : "Removed";
            plugin.actionLogger().log(sender.getName(), action, id.toString(), args[2]);
            return ok(sender, action + " " + args[2] + " (" + id + ").");
        } catch (java.io.IOException failure) {
            return fail(sender, "Could not save permissions. No grants changed.");
        }
    }

    private boolean reload(CommandSender sender, String[] args) {
        if (sender instanceof Player player && !player.isOp()) return denied(sender);
        if (args.length != 1 || !args[0].equalsIgnoreCase("reload")) return false;
        return plugin.reloadSettings()
                ? ok(sender, "AdminTools configuration reloaded.")
                : fail(sender, "Reload failed; the previous valid settings remain active.");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command,
                                                 String alias, String[] args) {
        List<String> values = new ArrayList<>();
        String name = command.getName().toLowerCase(Locale.ROOT);
        if ((name.equals("invsee") || name.equals("endersee")) && args.length == 1) {
            Bukkit.getOnlinePlayers().forEach(player -> values.add(player.getName()));
        } else if (name.equals("invsee") && args.length == 2) {
            values.add("edit");
        } else if (name.equals("adminaccess") && args.length == 1) {
            values.addAll(List.of("grant", "remove", "list"));
        } else if (name.equals("adminaccess") && args.length == 2) {
            Bukkit.getOnlinePlayers().forEach(player -> values.add(player.getName()));
        } else if (name.equals("adminaccess") && args.length == 3 && args[0].equalsIgnoreCase("grant")) {
            values.addAll(PermissionNodes.VALUES);
        } else if (name.equals("admintools") && args.length == 1) {
            values.add("reload");
        } else {
            values.addAll(plugin.auditCommands().complete(name, args));
        }
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        values.removeIf(value -> !value.toLowerCase(Locale.ROOT).startsWith(prefix));
        return values;
    }

    private static boolean denied(CommandSender sender) {
        return fail(sender, "You do not have permission to use that command.");
    }

    private static boolean fail(CommandSender sender, String message) {
        sender.sendMessage(message);
        return true;
    }

    private static boolean ok(CommandSender sender, String message) {
        sender.sendMessage(message);
        return true;
    }
}
