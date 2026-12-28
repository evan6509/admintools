package com.echubbuck.admintools.commands;

import com.echubbuck.admintools.AdminToolsMod;
import com.echubbuck.admintools.antixray.AntiXrayCompatibility;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;

/** Root maintenance command for live AdminTools configuration. */
public final class AdminToolsCommand {
    private AdminToolsCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("admintools")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .then(Commands.literal("reload")
                        .executes(ctx -> {
                            boolean loaded = AdminToolsMod.reloadConfiguration(ctx.getSource().getServer());
                            if (!loaded) {
                                ctx.getSource().sendFailure(Component.literal(
                                        "One or more AdminTools files failed validation; invalid files kept their previous settings. Check the server log."));
                                return 0;
                            }
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "§aReloaded AdminTools configuration and per-player access."), true);
                            AntiXrayCompatibility.conflict().ifPresent(mod -> ctx.getSource().sendSuccess(
                                    () -> Component.literal("§eIntegrated anti-xray is disabled because '"
                                            + mod + "' is installed."), false));
                            AdminToolsMod.getActionLogger().log(ctx.getSource().getTextName(),
                                    "RELOAD", "admintools", "success");
                            return 1;
                        })));
    }
}
