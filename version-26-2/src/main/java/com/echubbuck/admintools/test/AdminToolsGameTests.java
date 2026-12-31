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
    public void cursorSplitsAndConsumptionReconcile(GameTestHelper helper) {
        ServerPlayer p = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var tracker = AdminToolsMod.getItemMovementTracker();
        var ledger = AdminToolsMod.getItemLedger();
        var players = java.util.List.of(p);
        ItemStack stack = new ItemStack(Items.APPLE, 8);
        p.getInventory().setItem(0, stack);
        tracker.baselinePlayer(p);
        String uid = ItemUidComponent.get(stack).toString();
        ledger.updateCount(uid, 1);
        ledger.setOwnerLocation(uid, "container", "container");
        tracker.baselinePlayer(p);
        helper.assertTrue(ledger.entry(uid).count == 8 && p.getScoreboardName().equals(ledger.entry(uid).currentOwner),
                "baseline retained stale metadata");
        p.getInventory().setItem(0, ItemStack.EMPTY);
        p.containerMenu.setCarried(stack);
        tracker.scanPlayers(players);
        tracker.scanPlayers(players);
        p.containerMenu.setCarried(ItemStack.EMPTY);
        p.getInventory().setItem(1, stack);
        p.getInventory().setItem(2, stack.split(2));
        p.getInventory().setItem(3, stack.split(3));
        tracker.scanPlayers(players);
        helper.assertTrue(ledger.eventsByUid(uid).isEmpty() && ledger.entry(uid).count == 3,
                "cursor or split invented external movement");
        stack.consume(1, p);
        tracker.scanPlayers(players);
        helper.assertTrue(ledger.eventsByUid(uid).size() == 1
                && ledger.eventsByUid(uid).getFirst().action() == ItemAction.CONSUMED, "consumption misclassified");
        tracker.forgetPlayer(p.getUUID());
        helper.succeed();
    }

    @GameTest
    public void dragKeepsDestinationAndRevokeStopsEdits(GameTestHelper helper) {
        ServerPlayer admin = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ServerPlayer target = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var permissions = AdminToolsMod.getPermissionManager();
        permissions.grant(admin.getUUID(), "admintools.invsee.edit");
        var menu = new InvSeeScreenHandler(1, admin.getInventory(), target, true);
        var inv = target.getInventory();
        inv.setItem(0, new ItemStack(Items.EMERALD, 1));
        var manager = AdminToolsMod.getItemIdentityManager();
        var destination = manager.ensureIdentity(inv.getItem(0), "TEST", null, null);
        menu.setCarried(new ItemStack(Items.EMERALD, 10));
        var cursor = manager.ensureIdentity(menu.getCarried(), "TEST", null, null);
        menu.clicked(-999, 0, ContainerInput.QUICK_CRAFT, admin);
        for (int slot = 0; slot < 3; slot++) menu.clicked(slot, 1, ContainerInput.QUICK_CRAFT, admin);
        menu.clicked(-999, 2, ContainerInput.QUICK_CRAFT, admin);
        helper.assertTrue(menu.getCarried().getCount() == 1 && inv.getItem(0).getCount() == 4
                && inv.getItem(1).getCount() == 3 && inv.getItem(2).getCount() == 3, "drag lost quantity");
        helper.assertTrue(destination.equals(ItemUidComponent.get(inv.getItem(0)))
                && cursor.equals(ItemUidComponent.get(menu.getCarried())), "drag replaced an existing UID");
        var ids = java.util.Set.of(cursor, destination, ItemUidComponent.get(inv.getItem(1)), ItemUidComponent.get(inv.getItem(2)));
        AdminToolsMod.getItemDuplicateDetector().scanPlayers(java.util.List.of(target));
        for (UUID id : ids) helper.assertTrue(AdminToolsMod.getItemLedger().duplicateAlertCount(id.toString()) == 0,
                "normal drag raised a duplicate alert");
        permissions.remove(admin.getUUID(), "admintools.invsee.edit");
        menu.clicked(4, 0, ContainerInput.PICKUP, admin);
        helper.assertTrue(!menu.stillValid(admin) && inv.getItem(4).isEmpty(), "revoked viewer could edit");
        helper.succeed();
    }

    @GameTest
    public void partialWithdrawalKeepsParentAndDelayedReturnUsesPreviousOwner(GameTestHelper helper) {
        BlockPos pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, Blocks.BARREL);
        var barrel = helper.getBlockEntity(pos, BarrelBlockEntity.class);
        var player = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var tracker = AdminToolsMod.getContainerAuditTracker();
        var movement = AdminToolsMod.getItemMovementTracker();
        var ledger = AdminToolsMod.getItemLedger();
        tracker.setEnabled(true);
        var stack = new ItemStack(Items.IRON_INGOT, 8);
        barrel.setItem(0, stack);
        movement.baselinePlayer(player);
        tracker.onOpen(player, barrel);
        String parent = ItemUidComponent.get(stack).toString();
        ItemStack child = stack.split(3);
        player.getInventory().setItem(0, child);
        movement.scanPlayers(java.util.List.of(player));
        tracker.onClose(player, barrel);
        var source = ledger.entry(parent);
        var destination = ledger.entry(ItemUidComponent.get(child).toString());
        helper.assertTrue(source.count == 5 && "container".equals(source.currentOwner)
                && destination.count == 3 && player.getScoreboardName().equals(destination.currentOwner),
                "withdrawal assigned chest parent to viewer");
        player.getInventory().setItem(1, barrel.removeItemNoUpdate(0));
        movement.scanPlayers(java.util.List.of(player));
        helper.assertTrue(ledger.eventsByUid(parent).getLast().action() == ItemAction.CONTAINER_WITHDRAWAL
                && ledger.eventsByUid(parent).getLast().count() == 5, "stored container evidence lost");
        movement.forgetPlayer(player.getUUID());
        helper.succeed();
    }

    @GameTest
    public void chestSplitsAndPassThrough(GameTestHelper helper) {
        BlockPos pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, Blocks.BARREL);
        var barrel = helper.getBlockEntity(pos, BarrelBlockEntity.class);
        var first = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var second = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var tracker = AdminToolsMod.getContainerAuditTracker();
        tracker.setEnabled(true);
        var movement = AdminToolsMod.getItemMovementTracker();
        var players = java.util.List.of(first, second);
        var stack = new ItemStack(Items.DIAMOND, 4);
        first.getInventory().setItem(0, stack);
        movement.baselinePlayer(first);
        movement.baselinePlayer(second);
        String uid = ItemUidComponent.get(stack).toString();
        barrel.setItem(0, new ItemStack(Items.IRON_INGOT, 8));
        tracker.onOpen(first, barrel);
        tracker.onOpen(second, barrel);
        barrel.setItem(1, barrel.getItem(0).split(3));
        barrel.setItem(2, first.getInventory().removeItemNoUpdate(0));
        movement.scanPlayers(players);
        second.getInventory().setItem(0, barrel.removeItemNoUpdate(2));
        tracker.onClose(first, barrel);
        tracker.onClose(second, barrel);
        movement.scanPlayers(players);
        var summary = tracker.recentEvents().getLast();
        helper.assertTrue(summary.added().isEmpty() && summary.removed().isEmpty(), "false net movement");
        var ledger = AdminToolsMod.getItemLedger();
        helper.assertTrue(ledger.entry(uid).count == 4 && second.getScoreboardName().equals(ledger.entry(uid).currentOwner)
                && ledger.eventsByUid(uid).size() == 2, "pass-through lost or duplicated");
        players.forEach(player -> movement.forgetPlayer(player.getUUID()));
        helper.succeed();
    }

    @GameTest
    public void placementAndUnexplainedLossNeverBecomeGround(GameTestHelper helper) {
        var player = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var stack = new ItemStack(Items.STONE, 2);
        var tracker = AdminToolsMod.getItemMovementTracker();
        var ledger = AdminToolsMod.getItemLedger();
        var players = java.util.List.of(player);
        player.getInventory().setItem(0, stack);
        tracker.baselinePlayer(player);
        String uid = ItemUidComponent.get(stack).toString();
        for (int n = 0; n < 2; n++) {
            AdminToolsMod.getItemEventSink().onPlace(player, stack);
            stack.consume(1, player);
            tracker.scanPlayers(players);
        }
        helper.assertTrue(ledger.entry(uid).count == 0 && ledger.eventsByUid(uid).size() == 2
                && ledger.eventsByUid(uid).stream().allMatch(e -> e.action() == ItemAction.PLACE), "double placement debit");
        stack = new ItemStack(Items.OAK_LOG, 3);
        player.getInventory().setItem(0, stack);
        tracker.baselinePlayer(player);
        uid = ItemUidComponent.get(stack).toString();
        player.getInventory().setItem(0, ItemStack.EMPTY);
        tracker.scanPlayers(players);
        helper.assertTrue(ledger.eventsByUid(uid).getFirst().action() == ItemAction.UNKNOWN
                && !"ground".equals(ledger.entry(uid).currentOwner), "unexplained crafting loss was a drop");
        tracker.forgetPlayer(player.getUUID());
        helper.succeed();
    }

    @GameTest
    public void mergeEvidenceIsExclusive(GameTestHelper helper) {
        var player = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var tracker = AdminToolsMod.getItemMovementTracker();
        var ledger = AdminToolsMod.getItemLedger();
        var inv = player.getInventory();
        var players = java.util.List.of(player);
        for (int i = 0; i < 3; i++) inv.setItem(i, new ItemStack(Items.APPLE, 5));
        tracker.baselinePlayer(player);
        var first = inv.removeItemNoUpdate(1);
        var second = inv.removeItemNoUpdate(2);
        inv.getItem(0).grow(5);
        tracker.scanPlayers(players);
        for (ItemStack lost : java.util.List.of(first, second))
            helper.assertTrue("ACTIVE".equals(ledger.entry(ItemUidComponent.get(lost).toString()).status),
                    "ambiguous merge retired a live UID");
        inv.setItem(1, first);
        tracker.baselinePlayer(player);
        inv.removeItemNoUpdate(1);
        inv.getItem(0).grow(5);
        tracker.scanPlayers(players);
        helper.assertTrue("MERGED".equals(ledger.entry(ItemUidComponent.get(first).toString()).status),
                "compatible unique merge missed");
        inv.setItem(1, second);
        tracker.baselinePlayer(player);
        inv.removeItemNoUpdate(1);
        AdminToolsMod.getItemEventSink().onDrop(player, second);
        inv.getItem(0).grow(5);
        tracker.scanPlayers(players);
        var donor = ledger.entry(ItemUidComponent.get(second).toString());
        helper.assertTrue("ACTIVE".equals(donor.status) && "ground".equals(donor.currentOwner), "drop mistaken for merge");
        tracker.forgetPlayer(player.getUUID());
        helper.succeed();
    }

    @GameTest
    public void groundMergeRetiresOnlyAbsorbedDonor(GameTestHelper helper) {
        var receiver = pickupEntity(helper, new ItemStack(Items.APPLE, 4));
        var donor = pickupEntity(helper, new ItemStack(Items.APPLE, 3));
        String source = ItemUidComponent.get(donor.getItem()).toString();
        String destination = ItemUidComponent.get(receiver.getItem()).toString();
        try {
            var type = net.minecraft.world.entity.item.ItemEntity.class;
            var merge = type.getDeclaredMethod("merge", type, ItemStack.class, type, ItemStack.class);
            merge.setAccessible(true);
            merge.invoke(null, receiver, receiver.getItem(), donor, donor.getItem());
        } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
        var ledger = AdminToolsMod.getItemLedger();
        helper.assertTrue(ledger.entry(source).count == 0 && "MERGED".equals(ledger.entry(source).status)
                && ledger.entry(destination).count == 7 && ledger.entry(destination).parents.contains(source)
                && ledger.eventsByUid(source).getFirst().count() == 3, "incorrect ground merge");
        helper.succeed();
    }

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
        helper.assertTrue(helper.getLevel().addFreshEntity(entity), "pickup entity was not added");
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
    public void invseeThrowDoesNotBecomeAdminTransfer(GameTestHelper helper) {
        var admin = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var target = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var tracker = AdminToolsMod.getItemMovementTracker();
        var ledger = AdminToolsMod.getItemLedger();
        var stack = new ItemStack(Items.DIAMOND, 4);
        target.getInventory().setItem(0, stack);
        tracker.baselinePlayer(target);
        tracker.baselinePlayer(admin);
        String uid = ItemUidComponent.get(stack).toString();
        AdminToolsMod.getPermissionManager().grant(admin.getUUID(), "admintools.invsee.edit");
        var menu = new InvSeeScreenHandler(1, admin.getInventory(), target, true);
        menu.clicked(0, 1, ContainerInput.THROW, admin);
        tracker.scanPlayers(java.util.List.of(admin, target));
        helper.assertTrue(target.getInventory().getItem(0).isEmpty() && menu.getCarried().isEmpty(),
                "throw did not remove target slot");
        helper.assertTrue(ledger.eventsByUid(uid).stream().noneMatch(e -> e.action() == ItemAction.ADMIN_MOVE)
                && !admin.getScoreboardName().equals(ledger.entry(uid).currentOwner), "throw credited viewer");
        tracker.forgetPlayer(admin.getUUID());
        tracker.forgetPlayer(target.getUUID());
        helper.succeed();
    }

    @GameTest
    public void sameTickRecipientTakesPrecedenceOverMerge(GameTestHelper helper) {
        var first = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var second = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var tracker = AdminToolsMod.getItemMovementTracker();
        var ledger = AdminToolsMod.getItemLedger();
        first.getInventory().setItem(0, new ItemStack(Items.EMERALD, 3));
        first.getInventory().setItem(1, new ItemStack(Items.EMERALD, 5));
        tracker.baselinePlayer(first);
        tracker.baselinePlayer(second);
        var moved = first.getInventory().removeItemNoUpdate(1);
        String uid = ItemUidComponent.get(moved).toString();
        first.getInventory().getItem(0).grow(5);
        second.getInventory().setItem(0, moved);
        tracker.scanPlayers(java.util.List.of(second, first));
        helper.assertTrue(ledger.eventsByUid(uid).size() == 1
                && ledger.eventsByUid(uid).getFirst().action() == ItemAction.TRANSFER
                && "ACTIVE".equals(ledger.entry(uid).status), "receiver was retired or double-counted");
        tracker.forgetPlayer(first.getUUID());
        tracker.forgetPlayer(second.getUUID());
        helper.succeed();
    }

    @GameTest
    public void editableInvseeAttributesAdminMove(GameTestHelper helper) {
        ServerPlayer admin = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ServerPlayer target = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ItemStack stack = new ItemStack(Items.DIAMOND, 6);
        target.getInventory().setItem(0, stack);
        UUID uid = AdminToolsMod.getItemIdentityManager().ensureIdentity(
                stack, "TEST", target.getUUID(), target.getScoreboardName());
        AdminToolsMod.getPermissionManager().grant(admin.getUUID(), "admintools.invsee.edit");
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
        AdminToolsMod.getPermissionManager().grant(admin.getUUID(), "admintools.invsee.edit");
        InvSeeScreenHandler menu = new InvSeeScreenHandler(1, admin.getInventory(), target, true);
        for (int i = 0; i < 36; i++) {
            if (menu.slots.get(i).index != i) {
                helper.fail("target slot has incorrect menu index: " + i);
                return;
            }
        }
        menu.setCarried(new ItemStack(Items.EMERALD, 4));
        menu.clicked(-999, 0, ContainerInput.QUICK_CRAFT, admin);
        menu.clicked(5, 1, ContainerInput.QUICK_CRAFT, admin);
        menu.clicked(-999, 2, ContainerInput.QUICK_CRAFT, admin);
        if (target.getInventory().getItem(0).is(Items.GOLD_INGOT)
                && target.getInventory().getItem(0).getCount() == 1
                && target.getInventory().getItem(5).is(Items.EMERALD)
                && target.getInventory().getItem(5).getCount() == 4 && menu.getCarried().isEmpty()) {
            helper.succeed();
        } else {
            helper.fail("single-slot quickcraft changed the wrong slot or lost items");
        }
    }

    @GameTest
    public void readOnlyInvseeRejectsPickup(GameTestHelper helper) {
        ServerPlayer admin = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        ServerPlayer target = (ServerPlayer) helper.makeMockServerPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        target.getInventory().setItem(0, new ItemStack(Items.EMERALD, 3));
        AdminToolsMod.getPermissionManager().grant(admin.getUUID(), "admintools.invsee.edit");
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
