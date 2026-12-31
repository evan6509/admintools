package com.echubbuck.admintools.paper;

import com.echubbuck.admintools.common.GrantStore;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import java.util.UUID;

public final class PaperPermissionManager extends GrantStore {
    public PaperPermissionManager() {}
    PaperPermissionManager(java.nio.file.Path path) { super(path, path.resolveSibling("roles.json")); }

    public boolean canUse(CommandSender sender, String node) {
        if (!(sender instanceof Player player)) return true;
        return player.isOp() || player.hasPermission(node) || hasGrant(player.getUniqueId(), node);
    }

    public boolean hasGrant(UUID playerUuid, String node) {
        return hasPermission(playerUuid, node);
    }
}
