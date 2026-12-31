package com.echubbuck.admintools.test;

import com.echubbuck.admintools.AdminToolsMod;
import com.echubbuck.admintools.common.PermissionNodes;
import com.echubbuck.admintools.gui.EnderSeeScreenHandler;
import com.echubbuck.admintools.gui.InvSeeScreenHandler;
import com.echubbuck.admintools.identity.ItemUidComponent;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.ParseBox;
import net.minecraft.commands.ParseContext;
import net.minecraft.commands.ServerPlayerSuggestionContext;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;

/** Covers the command tree and inventory sections introduced in Minecraft 26.4. */
public class AdminTools26_4GameTests {
    @GameTest
    public void commandGrantsApplyToParsingAndSuggestions(GameTestHelper helper) {
        ServerPlayer player = (ServerPlayer) helper.makeMockServerPlayer(GameType.SURVIVAL);
        var commands = helper.getLevel().getServer().getCommands();
        var parser = commands.parseBox();
        var grants = AdminToolsMod.getPermissionManager();
        var source = player.createCommandSourceStack().withPermission(PermissionSet.NO_PERMISSIONS);
        var context = ParseContext.of(source);
        String give = "adminitem give Alex minecraft:diamond 3";
        helper.assertTrue(!accepts(parser, context, give), "ungranted adminitem give");
        try {
            grants.grant(player.getUUID(), PermissionNodes.ADMINITEM_GIVE);
            helper.assertTrue(accepts(parser, context, give), "grant missing from command source");
            helper.assertTrue(accepts(parser, ParseContext.of(player), give), "grant missing from player parser");
            helper.assertTrue(!accepts(parser, context, "adminitem remove Alex diamond"), "grant allowed removal");
            helper.assertTrue(!accepts(parser, context, "adminaccess list Alex"), "grant allowed access management");
            helper.assertTrue(!accepts(parser, context, "adminitem give Alex diamond 100"), "ignored count limit");
            var suggestions = commands.suggestionBox().parse("adminitem give", new ServerPlayerSuggestionContext(player));
            helper.assertTrue(!suggestions.parseResults().getReader().canRead(), "give missing from suggestion tree");
        } finally {
            grants.remove(player.getUUID(), PermissionNodes.ADMINITEM_GIVE);
        }
        helper.assertTrue(!accepts(parser, context, give), "revocation did not take effect");

        var operator = ParseContext.of(source.withPermission(PermissionSet.ALL_PERMISSIONS));
        helper.assertTrue(accepts(parser, operator, "adminaccess grant Alex admintools.*"), "operator cannot grant");
        helper.assertTrue(accepts(parser, operator, "containertrace -1 62 25"), "invalid coordinate arguments");
        helper.assertTrue(accepts(parser, operator, "itemtrace " + player.getUUID() + " 2"), "invalid trace arguments");
        helper.succeed();
    }

    private static boolean accepts(ParseBox parser, ParseContext context, String command) {
        try {
            parser.parse(command, context).unpack();
            return true;
        } catch (CommandSyntaxException denied) {
            return false;
        }
    }

    @GameTest
    public void itemCommandsExecuteWithParsedArguments(GameTestHelper helper) {
        ServerPlayer player = (ServerPlayer) helper.makeMockServerPlayer(GameType.SURVIVAL);
        var commands = helper.getLevel().getServer().getCommands();
        var source = player.createCommandSourceStack().withPermission(PermissionSet.ALL_PERMISSIONS)
                .withSuppressedOutput();
        commands.performPrefixedCommand(source, "adminitem give @s minecraft:diamond 3");
        ItemStack stack = player.getInventory().getItem(0);
        helper.assertTrue(stack.is(Items.DIAMOND) && stack.getCount() == 3 && ItemUidComponent.has(stack),
                "give did not deliver three identified diamonds");
        commands.performPrefixedCommand(source, "adminitem remove @s minecraft:diamond 2");
        helper.assertTrue(player.getInventory().getItem(0).getCount() == 1,
                "remove did not respect the parsed count");
        helper.succeed();
    }

    @GameTest
    public void viewerSectionsMatchVanillaChestMenus(GameTestHelper helper) {
        ServerPlayer viewer = (ServerPlayer) helper.makeMockServerPlayer(GameType.SURVIVAL);
        ServerPlayer target = (ServerPlayer) helper.makeMockServerPlayer(GameType.SURVIVAL);
        var ender = new EnderSeeScreenHandler(1, viewer.getInventory(), target);
        var inventory = new InvSeeScreenHandler(2, viewer.getInventory(), target, true);
        for (int i = 0; i < 36; i++) {
            helper.assertTrue(inventory.getSlot(i).getSection() == Slot.Section.CONTAINER, "invsee target " + i);
            if (i < 27) {
                helper.assertTrue(ender.getSlot(i).getSection() == Slot.Section.CONTAINER, "endersee target " + i);
            }
            Slot.Section expected = i < 27 ? Slot.Section.INVENTORY : Slot.Section.HOTBAR;
            helper.assertTrue(ender.getSlot(27 + i).getSection() == expected, "endersee viewer " + i);
            helper.assertTrue(inventory.getSlot(36 + i).getSection() == expected, "invsee viewer " + i);
        }
        target.getEnderChestInventory().setItem(0, new ItemStack(Items.EMERALD, 2));
        ender.clicked(0, 0, ContainerInput.PICKUP, viewer);
        helper.assertTrue(ender.getCarried().isEmpty() && target.getEnderChestInventory().getItem(0).getCount() == 2,
                "endersee allowed a pickup");
        helper.succeed();
    }
}
