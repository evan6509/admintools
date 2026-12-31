package com.echubbuck.admintools.identity;

import com.echubbuck.admintools.common.ItemAction;
import com.echubbuck.admintools.common.ItemMovementEvent;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import java.util.UUID;

public class ItemEventSink {
    private final ItemIdentityManager identityManager;
    private final ItemMovementTracker movementTracker;

    public ItemEventSink(ItemIdentityManager identityManager, ItemMovementTracker movementTracker) {
        this.identityManager = identityManager;
        this.movementTracker = movementTracker;
    }

    public ItemIdentityManager identityManager() {
        return identityManager;
    }

    public void onGive(Player target, ItemStack stack) {
        if (stack.isEmpty()) return;
        onDeliveredGive(target, stack, stack.getCount(), target.getScoreboardName());
    }

    /** Records the portion of a give that actually entered an inventory. */
    public void onDeliveredGive(Player target, ItemStack stack, int count, String actor) {
        if (stack.isEmpty() || count <= 0) return;
        String name = target.getScoreboardName();
        UUID uid = identityManager.ensureIdentity(stack, "ADMIN_GIVE", target.getUUID(), name);
        if (movementTracker != null) movementTracker.noteAdminMove(uid.toString());
        String eventActor = actor == null ? name : actor;
        identityManager.ledger().updateCount(uid.toString(), stack.getCount());
        identityManager.ledger().setOwnerLocation(uid.toString(), name, ItemIdentityManager.ownerKey(name));
        identityManager.ledger().recordEvent(ItemMovementEvent.of(
                uid.toString(), ItemAction.ADMIN_GIVE, identityManager.itemId(stack), count,
                eventActor, null, name, ItemIdentityManager.ownerKey(name)));
    }

    /** Records a give remainder that could not be delivered to the target. */
    public void onUndeliveredGive(Player target, ItemStack stack, int count, String actor) {
        if (stack.isEmpty() || count <= 0) return;
        String name = target.getScoreboardName();
        UUID uid = identityManager.ensureIdentity(stack, "ADMIN_GIVE", target.getUUID(), name);
        String eventActor = actor == null ? name : actor;
        identityManager.ledger().setOwnerLocation(uid.toString(), "unattributed", "undelivered");
        identityManager.ledger().setStatus(uid.toString(), "UNDELIVERED");
        identityManager.ledger().recordEvent(ItemMovementEvent.of(
                uid.toString(), ItemAction.UNDELIVERED, identityManager.itemId(stack), count,
                eventActor, name, "undelivered", "undelivered"));
    }

    /** Wraps the actual insertion, before vanilla restores the count of fully picked-up entities. */
    public boolean addPickedUpStack(Player player, ItemStack groundStack) {
        var inventory = player.getInventory();
        if (groundStack.isEmpty()) return inventory.add(groundStack);
        String name = player.getScoreboardName();
        UUID groundUid = identityManager.ensureIdentity(groundStack, "PICKUP", null, null);
        ItemStack original = groundStack.copy();
        ItemStack[] before = new ItemStack[inventory.getContainerSize()];
        for (int slot = 0; slot < before.length; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty()) identityManager.ensureIdentity(stack, "OBSERVE", player.getUUID(), name);
            before[slot] = stack.copy();
        }
        boolean inserted = inventory.add(groundStack);
        boolean remainder = !groundStack.isEmpty();
        boolean retainedGroundUid = false;
        java.util.List<String> destinations = new java.util.ArrayList<>();
        for (int slot = 0; slot < before.length; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || !ItemStack.isSameItemSameComponents(original, stack)) continue;
            int previous = ItemStack.isSameItemSameComponents(before[slot], stack) ? before[slot].getCount() : 0;
            int received = stack.getCount() - previous;
            if (received <= 0) continue;
            UUID uid = identityManager.ensureIdentity(stack, "PICKUP", player.getUUID(), name);
            if (uid.equals(groundUid)) {
                // A copied partial destination cannot share the live ground remainder's UID.
                if (remainder || retainedGroundUid) uid = identityManager.identifySplit(groundUid, stack);
                else retainedGroundUid = true;
            } else {
                identityManager.ledger().addParent(uid.toString(), groundUid.toString());
            }
            destinations.add(uid.toString());
            if (movementTracker != null) movementTracker.noteSinkPickup(uid.toString());
            identityManager.ledger().updateCount(uid.toString(), stack.getCount());
            identityManager.ledger().setOwnerLocation(uid.toString(), name, ItemIdentityManager.ownerKey(name));
            identityManager.ledger().recordEvent(ItemMovementEvent.of(
                    uid.toString(), ItemAction.PICKUP, identityManager.itemId(stack), received,
                    name, "ground", name, ItemIdentityManager.ownerKey(name)));
        }
        if (remainder) {
            identityManager.ledger().updateCount(groundUid.toString(), groundStack.getCount());
            identityManager.ledger().setOwnerLocation(groundUid.toString(), "ground", "ground");
        } else if (!retainedGroundUid && !destinations.isEmpty()) {
            identityManager.ledger().setStatus(groundUid.toString(), "MERGED");
            identityManager.ledger().updateCount(groundUid.toString(), 0);
            identityManager.ledger().setOwnerLocation(groundUid.toString(), name, String.join(",", destinations));
            identityManager.ledger().recordEvent(ItemMovementEvent.of(
                    groundUid.toString(), ItemAction.MERGE, identityManager.itemId(original), original.getCount(),
                    name, groundUid.toString(), String.join(",", destinations), ItemIdentityManager.ownerKey(name)));
        }
        return inserted;
    }

    public void onPickup(Player player, ItemStack stack) {
        if (stack.isEmpty()) return;
        String name = player.getScoreboardName();
        UUID uid = identityManager.ensureIdentity(stack, "PICKUP", player.getUUID(), name);
        if (movementTracker != null) movementTracker.noteSinkPickup(uid.toString());
        identityManager.ledger().setOwnerLocation(uid.toString(), name, ItemIdentityManager.ownerKey(name));
        identityManager.ledger().recordEvent(ItemMovementEvent.of(
                uid.toString(), ItemAction.PICKUP, identityManager.itemId(stack), stack.getCount(),
                name, "ground", name, ItemIdentityManager.ownerKey(name)));
    }

    public void onDrop(Player player, ItemStack stack) {
        if (stack.isEmpty()) return;
        String name = player.getScoreboardName();
        UUID uid = identityManager.ensureIdentity(stack, "DROP", player.getUUID(), name);
        if (movementTracker != null) movementTracker.noteSinkDrop(uid.toString());
        identityManager.ledger().setOwnerLocation(uid.toString(), "ground", "ground");
        identityManager.ledger().updateCount(uid.toString(), stack.getCount());
        identityManager.ledger().recordEvent(ItemMovementEvent.of(
                uid.toString(), ItemAction.DROP, identityManager.itemId(stack), stack.getCount(),
                name, name, "ground", "ground"));
    }

    public void onPlace(Player player, ItemStack handStack) {
        if (handStack.isEmpty()) return;
        String name = player.getScoreboardName();
        UUID uid = identityManager.getIdentity(handStack);
        if (uid == null) return;
        if (!player.hasInfiniteMaterials() && movementTracker != null) movementTracker.notePlace(uid.toString());
        identityManager.ledger().recordEvent(ItemMovementEvent.of(
                uid.toString(), ItemAction.PLACE, identityManager.itemId(handStack), 1,
                name, name, "placed", "placed"));
    }

    public void onItemEntitySpawn(ItemStack stack) {
        if (stack.isEmpty()) return;
        String uid = identityManager.ensureIdentity(stack, "UNKNOWN", null, null).toString();
        if (movementTracker != null) movementTracker.noteSinkDrop(uid);
        identityManager.ledger().setOwnerLocation(uid, "ground", "ground");
        identityManager.ledger().updateCount(uid, stack.getCount());
    }

    public void groundMerge(UUID donor, ItemStack result, int remaining, int moved) {
        if (donor == null || moved <= 0) return;
        String target = identityManager.ensureIdentity(result, "UNKNOWN", null, null).toString();
        String source = donor.toString();
        if (source.equals(target)) return;
        var ledger = identityManager.ledger();
        ledger.addParent(target, source);
        ledger.updateCount(target, result.getCount());
        ledger.updateCount(source, remaining);
        if (remaining == 0) ledger.setStatus(source, "MERGED");
        ledger.recordEvent(ItemMovementEvent.of(source, ItemAction.MERGE, identityManager.itemId(result),
                moved, null, source, target, "ground"));
    }

    public void destroyed(ItemStack stack) {
        var uid = identityManager.getIdentity(stack);
        if (uid == null) return;
        var ledger = identityManager.ledger();
        ledger.updateCount(uid.toString(), 0);
        ledger.setStatus(uid.toString(), "DESTROYED");
        ledger.recordEvent(ItemMovementEvent.of(uid.toString(), ItemAction.DESTROYED, identityManager.itemId(stack),
                stack.getCount(), null, "ground", null, "ground"));
    }
}
