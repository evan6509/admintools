package com.echubbuck.admintools.common;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.PermissionLevel;
import java.nio.file.Path;

public class PermissionManager extends GrantStore {
    public static final Permission OWNER = new Permission.HasCommandLevel(PermissionLevel.OWNERS);

    public PermissionManager() {}
    public PermissionManager(Path path, Path legacy) { super(path, legacy); }

    public boolean canUse(CommandSourceStack source, String node) {
        if (source.permissions().hasPermission(OWNER)) return true;
        ServerPlayer player = source.getPlayer();
        return player != null && hasPermission(player.getUUID(), node);
    }

}
