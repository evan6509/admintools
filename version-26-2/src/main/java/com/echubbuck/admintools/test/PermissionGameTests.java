package com.echubbuck.admintools.test;

import com.echubbuck.admintools.AdminToolsMod;
import com.echubbuck.admintools.common.PermissionNodes;
import com.echubbuck.admintools.identity.ItemUidComponent;
import com.mojang.authlib.GameProfile;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Exercise the registered commands with actual Minecraft operator levels on every Fabric target. */
public class PermissionGameTests {
    @GameTest
    public void onlyOwnersCanManageAccessAndReload(GameTestHelper helper) {
        var player = (ServerPlayer) helper.makeMockServerPlayer(GameType.SURVIVAL);
        var source = player.createCommandSourceStack();
        var owner = source.withPermission(LevelBasedPermissionSet.OWNER);
        var grants = AdminToolsMod.getPermissionManager();
        // GameProfileArgument requires a selector restricted to players.
        String list = "adminaccess list @s[type=player]";
        String remove = "adminaccess remove @s[type=player] admintools.*";
        try {
            helper.assertTrue(run(owner, "adminaccess grant @s[type=player] admintools.*"),
                    "OP4 could not grant access");
            helper.assertTrue(run(owner, list), "OP4 could not list access");
            helper.assertTrue(run(owner, "admintools reload"), "OP4 could not reload");
            for (var level : List.of(LevelBasedPermissionSet.GAMEMASTER, LevelBasedPermissionSet.ADMIN)) {
                var restricted = source.withPermission(level);
                String op = "OP" + level.level().id();
                helper.assertTrue(AdminToolsMod.hasAccess(restricted, PermissionNodes.ITEMTRACE),
                        op + " lost wildcard access after reload");
                helper.assertTrue(!run(restricted, list), op + " listed access");
                helper.assertTrue(!run(restricted, "adminaccess grant @s[type=player] admintools.invsee"),
                        op + " granted access");
                helper.assertTrue(!run(restricted, remove), op + " removed access");
                helper.assertTrue(!run(restricted, "admintools reload"), op + " reloaded configuration");
            }
            helper.assertTrue(run(owner, remove), "OP4 could not revoke access");
            helper.assertTrue(grants.permissionsFor(player.getUUID()).isEmpty(), "unexpected grants remained");
        } finally {
            grants.remove(player.getUUID(), PermissionNodes.ALL);
            grants.remove(player.getUUID(), PermissionNodes.INVSEE);
        }
        helper.succeed();
    }

    @GameTest
    public void onlyOwnersBypassPerPlayerGrants(GameTestHelper helper) {
        var player = (ServerPlayer) helper.makeMockServerPlayer(GameType.SURVIVAL);
        var console = helper.getLevel().getServer().createCommandSourceStack();
        for (var level : PermissionLevel.values()) {
            var permissions = LevelBasedPermissionSet.forLevel(level);
            var source = player.createCommandSourceStack().withPermission(permissions);
            boolean owner = level.id() == 4;
            for (String node : List.of(PermissionNodes.INVSEE, PermissionNodes.INVSEE_EDIT, PermissionNodes.ENDERSEE,
                    PermissionNodes.ITEMTRACE, PermissionNodes.CONTAINERTRACE, PermissionNodes.ADMINITEM_GIVE,
                    PermissionNodes.ADMINITEM_REMOVE)) {
                helper.assertTrue(AdminToolsMod.hasAccess(source, node) == owner,
                        "incorrect player access at level " + level.id() + " for " + node);
                helper.assertTrue(AdminToolsMod.hasAccess(console.withPermission(permissions), node) == owner,
                        "incorrect non-player access at level " + level.id() + " for " + node);
            }
        }
        helper.succeed();
    }

    @GameTest
    public void lowerOperatorsRespectScopedGrantsAndRevocation(GameTestHelper helper) {
        var player = (ServerPlayer) helper.makeMockServerPlayer(GameType.SURVIVAL);
        var source = player.createCommandSourceStack();
        var grants = AdminToolsMod.getPermissionManager();
        String give = "adminitem give @s minecraft:diamond";
        String remove = "adminitem remove @s minecraft:diamond";
        for (var level : List.of(LevelBasedPermissionSet.GAMEMASTER, LevelBasedPermissionSet.ADMIN)) {
            var restricted = source.withPermission(level);
            String op = "OP" + level.level().id();
            helper.assertTrue(!run(restricted, give), op + " gave an item without a grant");
            try {
                grants.grant(player.getUUID(), PermissionNodes.ADMINITEM_GIVE);
                helper.assertTrue(run(restricted, give), op + " could not use a scoped grant");
                helper.assertTrue(!run(restricted, remove), op + " used a give grant to remove an item");
            } finally {
                grants.remove(player.getUUID(), PermissionNodes.ADMINITEM_GIVE);
            }
            helper.assertTrue(!run(restricted, give), op + " ignored revocation");
        }
        helper.assertTrue(run(source.withPermission(LevelBasedPermissionSet.OWNER), remove),
                "OP4 could not remove an item without a grant");
        helper.succeed();
    }

    private static boolean run(CommandSourceStack source, String command) {
        var succeeded = new AtomicBoolean();
        source.getServer().getCommands().performPrefixedCommand(source.withSuppressedOutput()
                .withCallback((success, result) -> succeeded.set(success && result > 0)), command);
        return succeeded.get();
    }

    @GameTest
    public void onlyOwnersReceiveDuplicateAlerts(GameTestHelper helper) {
        var world = helper.getLevel();
        var players = new ArrayList<ServerPlayer>();
        var notified = new ArrayList<Integer>();
        UUID uid = UUID.randomUUID();
        for (var level : List.of(LevelBasedPermissionSet.GAMEMASTER, LevelBasedPermissionSet.ADMIN,
                LevelBasedPermissionSet.OWNER)) {
            int op = level.level().id();
            var player = new ServerPlayer(world.getServer(), world, new GameProfile(UUID.randomUUID(), "op" + op),
                    ClientInformation.createDefault()) {
                @Override public GameType gameMode() { return GameType.SURVIVAL; }
                @Override public PermissionSet permissions() { return level; }
                @Override public void sendSystemMessage(Component message) {
                    if (message.getString().contains(uid.toString())) notified.add(op);
                }
            };
            ItemStack stack = new ItemStack(Items.DIAMOND);
            ItemUidComponent.set(stack, uid);
            player.getInventory().setItem(0, stack);
            players.add(player);
        }
        AdminToolsMod.getItemDuplicateDetector().scanPlayers(players);
        helper.assertTrue(notified.equals(List.of(4)), "duplicate alert sent to OP levels " + notified);
        helper.succeed();
    }
}
