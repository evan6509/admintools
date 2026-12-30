package com.echubbuck.admintools.test;

import com.echubbuck.admintools.AdminToolsMod;
import com.echubbuck.admintools.common.ItemAction;
import com.echubbuck.admintools.common.ItemLedgerEntry;
import com.echubbuck.admintools.common.ItemMovementEvent;
import com.echubbuck.admintools.gui.InvSeeScreenHandler;
import com.echubbuck.admintools.container.ContainerAuditEvent;
import com.echubbuck.admintools.container.ContainerKey;
import com.echubbuck.admintools.identity.ItemUidComponent;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.impl.registry.sync.RegistrySyncManager;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractCraftingMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Fabric gametest integration tests for the item identity / anti-duplication system.
 *
 * <p>Test-only; inert in normal play. Run on a gametest-enabled server
 * (e.g. {@code ./gradlew :version-26-2:runGametest}).
 */
public class AdminToolsGameTests {

    @GameTest
    public void giveCreatesIdentity(GameTestHelper helper) {
        Player p = helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ItemStack stack = new ItemStack(Items.DIAMOND, 1);
        AdminToolsMod.getItemEventSink().onGive(p, stack);

        UUID uid = AdminToolsMod.getItemIdentityManager().getIdentity(stack);
        if (uid == null) {
            helper.fail("give did not create an identity");
            return;
        }
        ItemLedgerEntry entry = AdminToolsMod.getItemLedger().entry(uid.toString());
        if (entry == null) {
            helper.fail("identity not in ledger");
            return;
        }
        if (!"ADMIN_GIVE".equals(entry.creationSource)) {
            helper.fail("expected ADMIN_GIVE source, got " + entry.creationSource);
            return;
        }
        helper.succeed();
    }

    @GameTest
    public void pickupPreservesIdentity(GameTestHelper helper) {
        Player p = helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ItemStack stack = new ItemStack(Items.IRON_INGOT, 5);
        AdminToolsMod.getItemEventSink().onGive(p, stack);
        UUID first = AdminToolsMod.getItemIdentityManager().getIdentity(stack);
        if (first == null) {
            helper.fail("give did not create an identity");
            return;
        }

        AdminToolsMod.getItemEventSink().onPickup(p, stack);
        UUID second = AdminToolsMod.getItemIdentityManager().getIdentity(stack);
        if (first.equals(second)) {
            helper.succeed();
        } else {
            helper.fail("identity changed across a move: " + first + " -> " + second);
        }
    }

    @GameTest
    public void realFullPickupRecordsDeliveredQuantity(GameTestHelper helper) {
        ServerPlayer player = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var entity = pickupEntity(helper, new ItemStack(Items.DIAMOND, 10));
        UUID groundUid = ItemUidComponent.get(entity.getItem());
        entity.playerTouch(player);
        if (entity.isRemoved() && pickupCount(groundUid) == 10
                && player.getInventory().getItem(0).getCount() == 10
                && player.getScoreboardName().equals(AdminToolsMod.getItemLedger().entry(groundUid.toString()).currentOwner)) {
            helper.succeed();
        } else helper.fail("real full pickup did not record the delivered quantity/owner");
    }

    @GameTest
    public void realFullPickupMergeRetainsLineage(GameTestHelper helper) {
        ServerPlayer player = fullInventory(helper);
        player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 63));
        var entity = pickupEntity(helper, new ItemStack(Items.DIAMOND, 1));
        UUID groundUid = ItemUidComponent.get(entity.getItem());
        entity.playerTouch(player);
        UUID destination = ItemUidComponent.get(player.getInventory().getItem(0));
        if (entity.isRemoved() && pickupCount(destination) == 1
                && "MERGED".equals(AdminToolsMod.getItemLedger().entry(groundUid.toString()).status)
                && AdminToolsMod.getItemLedger().entry(destination.toString()).parents.contains(groundUid.toString())) {
            helper.succeed();
        } else helper.fail("full pickup merge did not preserve absorbed lineage");
    }

    @GameTest
    public void realPartialPickupRetainsGroundOwnership(GameTestHelper helper) {
        ServerPlayer player = fullInventory(helper);
        player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 63));
        var entity = pickupEntity(helper, new ItemStack(Items.DIAMOND, 10));
        UUID groundUid = ItemUidComponent.get(entity.getItem());
        entity.playerTouch(player);
        UUID destination = ItemUidComponent.get(player.getInventory().getItem(0));
        var groundEntry = AdminToolsMod.getItemLedger().entry(groundUid.toString());
        if (!entity.isRemoved() && entity.getItem().getCount() == 9 && groundEntry.count == 9
                && "ground".equals(groundEntry.currentOwner) && "ACTIVE".equals(groundEntry.status)
                && pickupCount(destination) == 1 && pickupCount(groundUid) == 0
                && AdminToolsMod.getItemLedger().entry(destination.toString()).parents.contains(groundUid.toString())) {
            helper.succeed();
        } else helper.fail("partial pickup quantity/ground owner/merge lineage incorrect");
    }

    @GameTest
    public void realPartialPickupIntoEmptySlotGetsChildIdentity(GameTestHelper helper) {
        ServerPlayer player = fullInventory(helper);
        player.getInventory().setItem(0, ItemStack.EMPTY);
        ItemStack stack = new ItemStack(Items.DIAMOND, 10);
        stack.set(DataComponents.MAX_STACK_SIZE, 1);
        var entity = pickupEntity(helper, stack);
        UUID groundUid = ItemUidComponent.get(entity.getItem());
        entity.playerTouch(player);
        UUID child = ItemUidComponent.get(player.getInventory().getItem(0));
        if (child != null && !child.equals(groundUid) && entity.getItem().getCount() == 9
                && player.getInventory().getItem(0).getCount() == 1 && pickupCount(child) == 1
                && AdminToolsMod.getItemLedger().entry(child.toString()).parents.contains(groundUid.toString())
                && "ground".equals(AdminToolsMod.getItemLedger().entry(groundUid.toString()).currentOwner)) {
            helper.succeed();
        } else helper.fail("partial insertion copied the ground UID or lost split lineage");
    }

    @GameTest
    public void realFailedPickupRecordsNoMovement(GameTestHelper helper) {
        ServerPlayer player = fullInventory(helper);
        var entity = pickupEntity(helper, new ItemStack(Items.DIAMOND, 10));
        UUID uid = ItemUidComponent.get(entity.getItem());
        entity.playerTouch(player);
        if (!entity.isRemoved() && entity.getItem().getCount() == 10 && pickupCount(uid) == 0) helper.succeed();
        else helper.fail("failed pickup recorded movement or changed the ground stack");
    }

    private static ServerPlayer fullInventory(GameTestHelper helper) {
        ServerPlayer player = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++)
            player.getInventory().setItem(slot, new ItemStack(Items.STONE, 64));
        return player;
    }

    private static net.minecraft.world.entity.item.ItemEntity pickupEntity(GameTestHelper helper, ItemStack stack) {
        var pos = helper.absolutePos(new BlockPos(1, 1, 1));
        var entity = new net.minecraft.world.entity.item.ItemEntity(helper.getLevel(), pos.getX(), pos.getY(), pos.getZ(), stack, 0, 0, 0);
        entity.setNoPickUpDelay();
        return entity;
    }

    private static int pickupCount(UUID uid) {
        if (uid == null) return -1;
        return AdminToolsMod.getItemLedger().eventsByUid(uid.toString()).stream()
                .filter(event -> event.action() == ItemAction.PICKUP).mapToInt(ItemMovementEvent::count).sum();
    }

    @GameTest
    public void assignCreatesDistinctIdentities(GameTestHelper helper) {
        Player p = helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ItemStack a = new ItemStack(Items.OAK_LOG, 40);
        ItemStack b = new ItemStack(Items.OAK_LOG, 24);

        UUID uidA = AdminToolsMod.getItemIdentityManager().assignIdentity(a, "SPLIT", p.getUUID(), p.getScoreboardName());
        UUID uidB = AdminToolsMod.getItemIdentityManager().assignIdentity(b, "SPLIT", p.getUUID(), p.getScoreboardName());

        if (!uidA.equals(uidB) && AdminToolsMod.getItemLedger().entry(uidA.toString()) != null
                && AdminToolsMod.getItemLedger().entry(uidB.toString()) != null) {
            helper.succeed();
        } else {
            helper.fail("split identities not distinct/registered");
        }
    }

    @GameTest
    public void duplicateIsDetected(GameTestHelper helper) {
        Player p1 = helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        Player p2 = helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        String name1 = p1.getScoreboardName();
        String name2 = p2.getScoreboardName();

        ItemStack s1 = new ItemStack(Items.DIAMOND, 1);
        ItemStack s2 = new ItemStack(Items.DIAMOND, 1);
        UUID shared = UUID.randomUUID();
        ItemUidComponent.set(s1, shared);
        ItemUidComponent.set(s2, shared);
        p1.getInventory().setItem(0, s1);
        p2.getInventory().setItem(0, s2);

        AdminToolsMod.getItemDuplicateDetector().scanPlayers(java.util.List.of(p1, p2));

        boolean alerted = false;
        for (ItemMovementEvent e : AdminToolsMod.getItemLedger().duplicateAlerts()) {
            if (e.action() == ItemAction.DUPLICATE_DETECTED && shared.toString().equals(e.uid())) {
                alerted = true;
                break;
            }
        }
        if (alerted) {
            helper.succeed();
        } else {
            helper.fail("duplicate of " + shared + " across " + name1 + " / " + name2 + " was not detected");
        }
    }

    @GameTest
    public void partialSplitGetsChildIdentity(GameTestHelper helper) {
        Player player = helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ItemStack parent = new ItemStack(Items.DIAMOND, 8);
        AdminToolsMod.getItemEventSink().onGive(player, parent);
        UUID parentUid = AdminToolsMod.getItemIdentityManager().getIdentity(parent);

        ItemStack child = parent.split(3);
        UUID childUid = AdminToolsMod.getItemIdentityManager().getIdentity(child);
        ItemLedgerEntry childEntry = childUid == null ? null
                : AdminToolsMod.getItemLedger().entry(childUid.toString());

        if (parentUid != null && childUid != null && !parentUid.equals(childUid)
                && childEntry != null && "SPLIT".equals(childEntry.creationSource)
                && childEntry.parents.contains(parentUid.toString())
                && parent.getCount() == 5 && child.getCount() == 3) {
            helper.succeed();
        } else {
            helper.fail("partial split did not receive distinct lineage");
        }
    }

    @GameTest
    public void legitimateSplitAcrossPlayersIsNotDuplicate(GameTestHelper helper) {
        Player sender = helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        Player receiver = helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ItemStack parent = new ItemStack(Items.EMERALD, 12);
        AdminToolsMod.getItemEventSink().onGive(sender, parent);
        ItemStack child = parent.split(4);
        UUID parentUid = AdminToolsMod.getItemIdentityManager().getIdentity(parent);
        UUID childUid = AdminToolsMod.getItemIdentityManager().getIdentity(child);
        sender.getInventory().setItem(0, parent);
        receiver.getInventory().setItem(0, child);

        AdminToolsMod.getItemDuplicateDetector().scanPlayers(java.util.List.of(sender, receiver));
        if (parentUid != null && childUid != null && !parentUid.equals(childUid)
                && duplicateCount(parentUid.toString()) == 0
                && duplicateCount(childUid.toString()) == 0) {
            helper.succeed();
        } else {
            helper.fail("legitimate partial transfer produced a duplicate alert");
        }
    }

    @GameTest
    public void resolvedDuplicateCanAlertAgain(GameTestHelper helper) {
        Player first = helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        Player second = helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ItemStack a = new ItemStack(Items.GOLD_INGOT, 1);
        ItemStack b = new ItemStack(Items.GOLD_INGOT, 1);
        UUID shared = UUID.randomUUID();
        ItemUidComponent.set(a, shared);
        ItemUidComponent.set(b, shared);
        first.getInventory().setItem(0, a);
        second.getInventory().setItem(0, b);

        AdminToolsMod.getItemDuplicateDetector().scanPlayers(java.util.List.of(first, second));
        int firstCount = duplicateCount(shared.toString());
        second.getInventory().setItem(0, ItemStack.EMPTY);
        AdminToolsMod.getItemDuplicateDetector().scanPlayers(java.util.List.of(first, second));
        second.getInventory().setItem(0, b);
        AdminToolsMod.getItemDuplicateDetector().scanPlayers(java.util.List.of(first, second));

        if (firstCount == 1 && duplicateCount(shared.toString()) == 2) {
            helper.succeed();
        } else {
            helper.fail("resolved UID did not generate a fresh duplicate alert");
        }
    }

    @GameTest
    public void missingLedgerEntryIsRecovered(GameTestHelper helper) {
        ItemStack stack = new ItemStack(Items.IRON_INGOT, 7);
        UUID uid = UUID.randomUUID();
        ItemUidComponent.set(stack, uid);
        AdminToolsMod.getItemIdentityManager().ensureIdentity(stack, "UNKNOWN", null, "RecoveredPlayer");
        ItemLedgerEntry entry = AdminToolsMod.getItemLedger().entry(uid.toString());
        if (entry != null && "RECOVERED".equals(entry.creationSource) && entry.count == 7) {
            helper.succeed();
        } else {
            helper.fail("tagged stack with missing ledger entry was not recovered");
        }
    }

    @GameTest
    public void editableInvseeAttributesAdminMove(GameTestHelper helper) {
        ServerPlayer admin = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ServerPlayer target = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ItemStack stack = new ItemStack(Items.DIAMOND, 6);
        target.getInventory().setItem(0, stack);
        UUID uid = AdminToolsMod.getItemIdentityManager().ensureIdentity(
                stack, "TEST", target.getUUID(), target.getScoreboardName());
        InvSeeScreenHandler menu = new InvSeeScreenHandler(1, admin.getInventory(), target, true);

        menu.clicked(0, 0, ContainerInput.PICKUP, admin);

        boolean attributed = false;
        for (ItemMovementEvent event : AdminToolsMod.getItemLedger().eventsByUid(uid.toString())) {
            if (event.action() == ItemAction.ADMIN_MOVE
                    && admin.getScoreboardName().equals(event.actor())
                    && target.getScoreboardName().equals(event.from())
                    && admin.getScoreboardName().equals(event.to())
                    && event.count() == 6) {
                attributed = true;
                break;
            }
        }
        if (target.getInventory().getItem(0).isEmpty() && attributed) {
            helper.succeed();
        } else {
            helper.fail("editable invsee did not attribute the item move to the admin");
        }
    }

    @GameTest
    public void invseeSingleSlotQuickcraftUsesSelectedSlot(GameTestHelper helper) {
        ServerPlayer admin = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ServerPlayer target = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        target.getInventory().setItem(0, new ItemStack(Items.GOLD_INGOT, 1));
        InvSeeScreenHandler menu = new InvSeeScreenHandler(1, admin.getInventory(), target, true);
        for (int i = 0; i < 36; i++) {
            if (menu.slots.get(i).index != i) {
                helper.fail("target slot has incorrect menu index: " + i);
                return;
            }
        }
        ItemStack cursor = dragStack(4);
        UUID parent = ItemUidComponent.get(cursor);
        menu.setCarried(cursor);
        drag(menu, admin, 0, 5);
        ItemStack placed = target.getInventory().getItem(5);
        helper.assertTrue(target.getInventory().getItem(0).is(Items.GOLD_INGOT)
                && target.getInventory().getItem(0).getCount() == 1, "wrong slot changed");
        checkDragStack(helper, placed, 4);
        helper.assertTrue(menu.getCarried().isEmpty() && parent.equals(ItemUidComponent.get(placed)),
                "one-slot move should keep the original identity");

        menu.clicked(5, 0, ContainerInput.PICKUP, admin);
        drag(menu, admin, 1, 7);
        checkDragStack(helper, menu.getCarried(), 3);
        helper.assertTrue(parent.equals(ItemUidComponent.get(menu.getCarried())), "cursor lost parent");
        helper.assertTrue(AdminToolsMod.getItemLedger().entry(parent.toString()).count == 3,
                "single-slot split left the wrong cursor count in the ledger");
        checkDragChild(helper, target.getInventory().getItem(7), 1, parent);
        helper.succeed();
    }

    @GameTest
    public void quickcraftSplitsEvenlyWithoutDuplicateIdentities(GameTestHelper helper) {
        ServerPlayer player = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var menu = player.inventoryMenu;
        menu.getSlot(12).set(dragStack(9));
        var tracker = AdminToolsMod.getItemMovementTracker();
        tracker.baselinePlayer(player);
        menu.clicked(12, 0, ContainerInput.PICKUP, player);
        UUID parent = ItemUidComponent.get(menu.getCarried());
        drag(menu, player, 0, 9, 10, 11);
        helper.assertTrue(menu.getCarried().isEmpty(), "even drag left a cursor remainder");
        var identities = new HashSet<UUID>();
        for (int index : List.of(9, 10, 11)) {
            ItemStack stack = menu.getSlot(index).getItem();
            UUID uid = checkDragStack(helper, stack, 3);
            helper.assertTrue(identities.add(uid), "even drag duplicated an identity");
            if (!parent.equals(uid)) checkDragChild(helper, stack, 3, parent);
        }
        helper.assertTrue(identities.contains(parent), "fully placed cursor lost its identity");
        helper.assertTrue(AdminToolsMod.getItemLedger().entry(parent.toString()).count == 3,
                "ledger still counts the whole original cursor");
        AdminToolsMod.getItemDuplicateDetector().scanPlayers(List.of(player));
        helper.assertTrue(duplicateCount(parent.toString()) == 0, "legitimate drag triggered an alert");
        tracker.scanPlayers(List.of(player));
        tracker.forgetPlayer(player.getUUID());
        helper.assertTrue(AdminToolsMod.getItemLedger().eventsByUid(parent.toString()).stream()
                .noneMatch(e -> e.action() == ItemAction.DROP), "drag split was counted as a drop");
        helper.succeed();
    }

    @GameTest
    public void quickcraftIntoCraftingInputsKeepsItemsInTheScan(GameTestHelper helper) {
        // Updating the inventory recipe preview needs the GameTest player's embedded connection.
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        try {
            var table = new CraftingMenu(1, player.getInventory(),
                    ContainerLevelAccess.create(helper.getLevel(), player.blockPosition()));
            for (var menu : List.of(player.inventoryMenu, table)) {
                checkGridDrag(helper, player, menu, false);
                checkGridDrag(helper, player, menu, true);
                checkShiftCraftRetainsIdentity(helper, player, menu);
            }
        } finally {
            player.containerMenu = player.inventoryMenu;
            AdminToolsMod.getItemMovementTracker().forgetPlayer(player.getUUID());
            player.level().getServer().getPlayerList().remove(player);
        }
        helper.succeed();
    }

    private static void checkShiftCraftRetainsIdentity(GameTestHelper helper, ServerPlayer player, AbstractCraftingMenu menu) {
        ItemStack boots = new ItemStack(Items.LEATHER_BOOTS);
        UUID uid = AdminToolsMod.getItemIdentityManager().ensureIdentity(
                boots, "TEST", player.getUUID(), player.getScoreboardName());
        menu.getSlot(1).set(boots);
        menu.getSlot(2).set(new ItemStack(Items.DYE.red()));
        var tracker = AdminToolsMod.getItemMovementTracker();
        tracker.baselinePlayer(player);
        UUID dye = ItemUidComponent.get(menu.getSlot(2).getItem());
        helper.assertTrue(uid.equals(ItemUidComponent.get(menu.getResultSlot().getItem())), "recipe lost the boots UID");
        menu.clicked(0, 0, ContainerInput.QUICK_MOVE, player);
        tracker.scanPlayers(List.of(player));
        helper.assertTrue(menu.slots.stream().anyMatch(slot -> slot.container == player.getInventory()
                && slot.getItem().has(DataComponents.DYED_COLOR) && uid.equals(ItemUidComponent.get(slot.getItem()))),
                "dyed boots missing from inventory");
        var entry = AdminToolsMod.getItemLedger().entry(uid.toString());
        helper.assertTrue(entry.count == 1 && "ACTIVE".equals(entry.status), "shift-crafted boots marked consumed");
        helper.assertTrue("CONSUMED".equals(AdminToolsMod.getItemLedger().entry(dye.toString()).status),
                "shift-craft did not consume dye");
    }

    private static void checkGridDrag(GameTestHelper helper, ServerPlayer player, AbstractCraftingMenu menu,
                                      boolean onePerSlot) {
        player.containerMenu = menu;
        var tracker = AdminToolsMod.getItemMovementTracker();
        int storage = menu.findSlot(player.getInventory(), 9).orElseThrow();
        int crafts = onePerSlot ? 1 : 2;
        menu.getSlot(storage).set(new ItemStack(Items.OAK_PLANKS, onePerSlot ? 3 : 4));
        tracker.baselinePlayer(player);
        UUID parent = ItemUidComponent.get(menu.getSlot(storage).getItem());
        menu.clicked(storage, 0, ContainerInput.PICKUP, player);
        int lower = 1 + menu.getGridWidth();
        drag(menu, player, onePerSlot ? 1 : 0, 1, lower);
        if (onePerSlot) {
            helper.assertTrue(menu.getCarried().getCount() == 1 && parent.equals(ItemUidComponent.get(menu.getCarried())),
                    "remaining plank lost its identity");
            menu.clicked(storage, 0, ContainerInput.PICKUP, player);
        }
        tracker.scanPlayers(List.of(player));
        UUID first = ItemUidComponent.get(menu.getSlot(1).getItem());
        UUID second = ItemUidComponent.get(menu.getSlot(lower).getItem());
        boolean parentInGrid = parent.equals(first) || parent.equals(second);
        helper.assertTrue(menu.getCarried().isEmpty() && first != null && second != null && !first.equals(second)
                && parentInGrid != onePerSlot, "crafting inputs lost drag identities");
        ItemStack preview = menu.getResultSlot().getItem();
        helper.assertTrue(preview.is(Items.STICK) && preview.getCount() == 4 && ItemUidComponent.get(preview) == null,
                "missing or tracked recipe preview");

        var ledger = AdminToolsMod.getItemLedger();
        for (int craft = 1; craft <= crafts; craft++) {
            menu.clicked(0, 0, ContainerInput.PICKUP, player);
            tracker.scanPlayers(List.of(player));
            helper.assertTrue(menu.getCarried().is(Items.STICK) && menu.getCarried().getCount() == 4 * craft,
                    "incorrect crafted quantity");
            for (UUID uid : List.of(first, second)) {
                helper.assertTrue(ledger.eventsByUid(uid.toString()).stream()
                        .noneMatch(e -> e.action() == ItemAction.DROP || e.action() == ItemAction.CONTAINER_DEPOSIT),
                        "crafting input was reported as leaving the player");
                var entry = ledger.entry(uid.toString());
                String expectedStatus = craft == crafts ? "CONSUMED" : "ACTIVE";
                helper.assertTrue(entry.count == crafts - craft && expectedStatus.equals(entry.status),
                        "incorrect crafting ingredient count or status");
            }
        }
        menu.clicked(menu.findSlot(player.getInventory(), 10).orElseThrow(), 0, ContainerInput.PICKUP, player);
    }

    @GameTest
    public void quickcraftAcrossTicksAccountsForOnlyThePlacedItems(GameTestHelper helper) {
        ServerPlayer player = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var menu = player.inventoryMenu;
        var tracker = AdminToolsMod.getItemMovementTracker();
        menu.getSlot(12).set(dragStack(7));
        UUID parent = ItemUidComponent.get(menu.getSlot(12).getItem());
        tracker.baselinePlayer(player);
        menu.clicked(12, 0, ContainerInput.PICKUP, player);
        tracker.scanPlayers(List.of(player));
        drag(menu, player, 1, 9);
        tracker.scanPlayers(List.of(player));
        drag(menu, player, 1, 10, 11);
        menu.clicked(12, 0, ContainerInput.PICKUP, player);
        ItemStack remainder = menu.getSlot(12).getItem();
        helper.assertTrue(parent.equals(checkDragStack(helper, remainder, 4)), "incorrect mixed drag remainder");
        // An independent loss in this tick should still be visible to the scanner.
        remainder.shrink(1);
        tracker.scanPlayers(List.of(player));
        tracker.forgetPlayer(player.getUUID());
        int dropped = AdminToolsMod.getItemLedger().eventsByUid(parent.toString()).stream()
                .filter(e -> e.action() == ItemAction.DROP).mapToInt(ItemMovementEvent::count).sum();
        helper.assertTrue(dropped == 1, "expected just the independent loss, got " + dropped);
        helper.succeed();
    }

    @GameTest
    public void invseeQuickcraftRetainsCursorAndOccupiedSlotIdentities(GameTestHelper helper) {
        ServerPlayer admin = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ServerPlayer target = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var menu = new InvSeeScreenHandler(1, admin.getInventory(), target, true);
        menu.setCarried(dragStack(13));
        UUID parent = ItemUidComponent.get(menu.getCarried());
        ItemStack almostFull = dragStack(63);
        ItemStack full = dragStack(64);
        target.getInventory().setItem(2, almostFull);
        target.getInventory().setItem(3, full);

        drag(menu, admin, 0, 2, 3, 4, 36);
        helper.assertTrue(ItemUidComponent.get(almostFull).equals(checkDragStack(helper, menu.getSlot(2).getItem(), 64)),
                "merge replaced the destination identity");
        helper.assertTrue(ItemUidComponent.get(full).equals(checkDragStack(helper, menu.getSlot(3).getItem(), 64)),
                "full slot changed identity");
        helper.assertTrue(parent.equals(checkDragStack(helper, menu.getCarried(), 6)), "remainder lost parent");
        var remainder = AdminToolsMod.getItemLedger().entry(parent.toString());
        helper.assertTrue(remainder.count == 6 && "ACTIVE".equals(remainder.status), "wrong remainder in ledger");
        UUID top = checkDragChild(helper, target.getInventory().getItem(4), 3, parent);
        UUID bottom = checkDragChild(helper, admin.getInventory().getItem(9), 3, parent);
        helper.assertTrue(!top.equals(bottom), "target and viewer share an identity");
        var ledger = AdminToolsMod.getItemLedger();
        helper.assertTrue(ledger.eventsByUid(top.toString()).stream().anyMatch(
                e -> e.action() == ItemAction.ADMIN_MOVE && e.count() == 3 && admin.getScoreboardName().equals(e.actor())
                        && e.location().endsWith("cursor -> target-slot:4")), "missing drag split attribution");
        helper.assertTrue(ledger.eventsByUid(ItemUidComponent.get(almostFull).toString()).stream().anyMatch(
                e -> e.action() == ItemAction.ADMIN_MOVE && e.count() == 1
                        && e.location().endsWith("cursor -> target-slot:2")), "missing drag merge attribution");
        helper.succeed();
    }

    @GameTest
    public void quickcraftMergesOnlyThePlacedAmounts(GameTestHelper helper) {
        ServerPlayer player = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var menu = player.inventoryMenu;
        var ledger = AdminToolsMod.getItemLedger();
        menu.setCarried(dragStack(4));
        UUID parent = ItemUidComponent.get(menu.getCarried());
        var destinations = new HashSet<UUID>();
        for (int slot : List.of(9, 10)) {
            ItemStack stack = dragStack(8);
            destinations.add(ItemUidComponent.get(stack));
            menu.getSlot(slot).set(stack);
        }
        drag(menu, player, 0, 9, 10);
        for (int slot : List.of(9, 10)) {
            UUID uid = checkDragStack(helper, menu.getSlot(slot).getItem(), 10);
            var entry = ledger.entry(uid.toString());
            helper.assertTrue(destinations.remove(uid) && entry.count == 10 && entry.parents.contains(parent.toString()),
                    "merged stack lost its identity, count or lineage");
        }
        var source = ledger.entry(parent.toString());
        helper.assertTrue(menu.getCarried().isEmpty() && source.count == 0 && "MERGED".equals(source.status),
                "absorbed cursor still active");
        helper.assertTrue(ledger.eventsByUid(parent.toString()).stream().filter(e -> e.action() == ItemAction.MERGE)
                .mapToInt(ItemMovementEvent::count).sum() == 4, "incorrect total merged quantity");
        helper.succeed();
    }

    @GameTest
    public void quickcraftOnePerSlotKeepsIndependentChildren(GameTestHelper helper) {
        ServerPlayer player = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var menu = player.inventoryMenu;
        menu.setCarried(dragStack(5));
        UUID parent = ItemUidComponent.get(menu.getCarried());
        drag(menu, player, 1, 9, 10);
        helper.assertTrue(parent.equals(checkDragStack(helper, menu.getCarried(), 3)), "remainder lost parent");
        UUID first = checkDragChild(helper, menu.getSlot(9).getItem(), 1, parent);
        UUID second = checkDragChild(helper, menu.getSlot(10).getItem(), 1, parent);
        helper.assertTrue(!first.equals(second), "one-per-slot drag duplicated the split child");
        helper.succeed();
    }

    private static void drag(AbstractContainerMenu menu, Player player, int type, int... slots) {
        menu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(0, type), ContainerInput.QUICK_CRAFT, player);
        for (int slot : slots) {
            menu.clicked(slot, AbstractContainerMenu.getQuickcraftMask(1, type), ContainerInput.QUICK_CRAFT, player);
        }
        menu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(2, type), ContainerInput.QUICK_CRAFT, player);
    }

    private static ItemStack dragStack(int count) {
        ItemStack stack = new ItemStack(Items.EMERALD, count);
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putString("example:kept", "value"));
        AdminToolsMod.getItemIdentityManager().ensureIdentity(stack, "TEST", null, null);
        return stack;
    }

    private static UUID checkDragStack(GameTestHelper helper, ItemStack stack, int count) {
        helper.assertTrue(stack.is(Items.EMERALD) && stack.getCount() == count, "expected " + count + " emeralds");
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        helper.assertTrue(data != null && "value".equals(data.copyTag().getString("example:kept").orElse(null)),
                "drag lost custom data");
        UUID uid = ItemUidComponent.get(stack);
        helper.assertTrue(uid != null, "drag lost stack identity");
        return uid;
    }

    private static UUID checkDragChild(GameTestHelper helper, ItemStack stack, int count, UUID parent) {
        UUID child = checkDragStack(helper, stack, count);
        var entry = AdminToolsMod.getItemLedger().entry(child.toString());
        helper.assertTrue(!parent.equals(child) && entry != null && "SPLIT".equals(entry.creationSource)
                && entry.parents.contains(parent.toString()) && entry.count == count, "missing drag split lineage");
        return child;
    }

    @GameTest
    public void readOnlyInvseeRejectsPickup(GameTestHelper helper) {
        ServerPlayer admin = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ServerPlayer target = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        target.getInventory().setItem(0, new ItemStack(Items.EMERALD, 3));
        InvSeeScreenHandler menu = new InvSeeScreenHandler(1, admin.getInventory(), target, false);

        menu.clicked(0, 0, ContainerInput.PICKUP, admin);

        if (target.getInventory().getItem(0).getCount() == 3 && menu.getCarried().isEmpty()) {
            helper.succeed();
        } else {
            helper.fail("read-only invsee allowed an item pickup");
        }
    }

    @GameTest
    public void concurrentContainerViewersShareOneSession(GameTestHelper helper) {
        BlockPos pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, Blocks.BARREL);
        BarrelBlockEntity barrel = helper.getBlockEntity(pos, BarrelBlockEntity.class);
        ServerPlayer first = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ServerPlayer second = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var tracker = AdminToolsMod.getContainerAuditTracker();
        tracker.setEnabled(true);
        ContainerKey key = tracker.keyFor(barrel);
        int before = tracker.recentFor(key, 20).size();

        tracker.onOpen(first, barrel);
        tracker.onOpen(second, barrel);
        barrel.setItem(0, new ItemStack(Items.IRON_INGOT, 4));
        tracker.onClose(first, barrel);
        int afterFirstClose = tracker.recentFor(key, 20).size();
        tracker.onClose(second, barrel);
        java.util.List<ContainerAuditEvent> events = tracker.recentFor(key, 20);

        ContainerAuditEvent event = events.isEmpty() ? null : events.getLast();
        if (afterFirstClose == before && events.size() == before + 1
                && event != null && event.player().startsWith("multiple:")
                && event.added().getOrDefault("minecraft:iron_ingot", 0) == 4) {
            helper.succeed();
        } else {
            helper.fail("overlapping viewers were not combined into one shared session");
        }
    }

    @GameTest
    public void doubleChestUsesCanonicalCombinedAudit(GameTestHelper helper) {
        BlockPos leftPos = new BlockPos(1, 1, 1);
        BlockPos rightPos = new BlockPos(2, 1, 1);
        BlockState leftState = Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.NORTH)
                .setValue(ChestBlock.TYPE, ChestType.LEFT);
        BlockState rightState = Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.NORTH)
                .setValue(ChestBlock.TYPE, ChestType.RIGHT);
        helper.setBlock(leftPos, leftState);
        helper.setBlock(rightPos, rightState);
        helper.setBlock(leftPos, leftState);
        ChestBlockEntity left = helper.getBlockEntity(leftPos, ChestBlockEntity.class);
        ChestBlockEntity right = helper.getBlockEntity(rightPos, ChestBlockEntity.class);
        ServerPlayer player = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var tracker = AdminToolsMod.getContainerAuditTracker();
        tracker.setEnabled(true);
        ContainerKey leftKey = tracker.keyFor(left);
        ContainerKey rightKey = tracker.keyFor(right);

        tracker.onOpen(player, left);
        right.setItem(0, new ItemStack(Items.DIAMOND, 2));
        tracker.onClose(player, left);
        java.util.List<ContainerAuditEvent> events = tracker.recentFor(leftKey, 20);
        ContainerAuditEvent event = events.isEmpty() ? null : events.getLast();

        if (leftKey.equals(rightKey) && event != null
                && event.added().getOrDefault("minecraft:diamond", 0) == 2) {
            helper.succeed();
        } else {
            helper.fail("double chest halves did not share a combined audit session");
        }
    }

    @GameTest
    public void uidMigratesFromLegacyComponent(GameTestHelper helper) {
        ItemStack stack = new ItemStack(Items.DIAMOND, 1);
        UUID expected = UUID.randomUUID();
        stack.set(ItemUidComponent.LEGACY_TYPE, expected);

        UUID actual = ItemUidComponent.get(stack);
        CustomData customData = stack.get(DataComponents.CUSTOM_DATA);
        String stored = customData == null
                ? null
                : customData.copyTag().getString(ItemUidComponent.UID_KEY).orElse(null);

        if (expected.equals(actual)
                && expected.toString().equals(stored)
                && stack.get(ItemUidComponent.LEGACY_TYPE) == null) {
            helper.succeed();
        } else {
            helper.fail("legacy uid was not migrated into vanilla custom_data");
        }
    }

    @GameTest
    public void uidIsStrippedFromEncodedItemStack(GameTestHelper helper) {
        ItemStack stack = new ItemStack(Items.DIAMOND, 1);
        CompoundTag customTag = new CompoundTag();
        customTag.putString("example:kept", "value");
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(customTag));
        ItemUidComponent.set(stack, UUID.randomUUID());

        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(
                Unpooled.buffer(), helper.getLevel().registryAccess());
        ItemStack.STREAM_CODEC.encode(buffer, stack);
        ItemStack decoded = ItemStack.STREAM_CODEC.decode(buffer);
        buffer.release();

        CustomData sentData = decoded.get(DataComponents.CUSTOM_DATA);
        CompoundTag sentTag = sentData == null ? new CompoundTag() : sentData.copyTag();

        if (!sentTag.contains(ItemUidComponent.UID_KEY)
                && ItemUidComponent.get(decoded) == null
                && "value".equals(sentTag.getString("example:kept").orElse(null))) {
            helper.succeed();
        } else {
            helper.fail("network sanitizer removed unrelated data or leaked the uid");
        }
    }

    @GameTest
    public void uidDoesNotAffectVanillaStackMatching(GameTestHelper helper) {
        ItemStack first = new ItemStack(Items.DIAMOND, 1);
        ItemStack second = new ItemStack(Items.DIAMOND, 1);
        ItemUidComponent.set(first, UUID.randomUUID());
        ItemUidComponent.set(second, UUID.randomUUID());

        if (ItemStack.isSameItemSameComponents(first, second)) {
            helper.succeed();
        } else {
            helper.fail("uid prevented otherwise identical stacks from matching");
        }
    }

    @GameTest
    public void legacyUidIsExcludedFromRegistrySync(GameTestHelper helper) {
        var registry = BuiltInRegistries.DATA_COMPONENT_TYPE;
        int legacyId = registry.getId(ItemUidComponent.LEGACY_TYPE);
        helper.assertTrue(legacyId == registry.size() - 1,
                "legacy uid must occupy the final raw ID so filtering cannot leave a hole");

        Map<Identifier, Object2IntMap<Identifier>> registryMap =
                RegistrySyncManager.createAndPopulateRegistryMap();
        Object2IntMap<Identifier> synced = registryMap == null
                ? null : registryMap.get(registry.key().identifier());
        boolean hasAnotherModdedComponent = registry.keySet().stream()
                .anyMatch(id -> !Identifier.DEFAULT_NAMESPACE.equals(id.getNamespace())
                        && !ItemUidComponent.LEGACY_ID.equals(id));
        if (hasAnotherModdedComponent) {
            helper.assertTrue(synced != null && synced.size() == legacyId
                            && !synced.containsKey(ItemUidComponent.LEGACY_ID),
                    "only the legacy uid should be absent from component registry sync");
            for (int id = 0; id < legacyId; id++) {
                Identifier key = registry.getKey(registry.byId(id));
                helper.assertTrue(synced.containsKey(key) && synced.getInt(key) == id,
                        "registry sync changed the raw ID for " + key);
            }
        } else {
            helper.assertTrue(synced == null, "legacy uid alone should not require component registry sync");
        }
        helper.succeed();
    }

    private static int duplicateCount(String uid) {
        int count = 0;
        for (ItemMovementEvent event : AdminToolsMod.getItemLedger().duplicateAlerts()) {
            if (uid.equals(event.uid())) count++;
        }
        return count;
    }
}
