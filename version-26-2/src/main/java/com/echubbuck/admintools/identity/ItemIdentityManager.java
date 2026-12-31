package com.echubbuck.admintools.identity;

import com.echubbuck.admintools.common.ItemIdentity;
import com.echubbuck.admintools.common.ItemAction;
import com.echubbuck.admintools.common.ItemLedger;
import com.echubbuck.admintools.common.ItemMovementEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

import java.util.UUID;

public class ItemIdentityManager {
    private final ItemLedger ledger;
    private final java.util.Map<String, Integer> splits = new java.util.HashMap<>();

    public void noteSplit(UUID parent, int amount) {
        if (amount > 0) splits.merge(parent.toString(), amount, Integer::sum);
    }

    int splitAmount(String parent) { return splits.getOrDefault(parent, 0); }
    void clearSplits() { splits.clear(); }

    public ItemIdentityManager(ItemLedger ledger) {
        this.ledger = ledger;
    }

    public ItemLedger ledger() {
        return ledger;
    }

    public UUID ensureIdentity(ItemStack stack, String source, UUID creator, String ownerName) {
        UUID existing = ItemUidComponent.get(stack);
        if (existing != null) {
            if (!ledger.has(existing.toString())) {
                ItemIdentity recovered = ItemIdentity.create(existing, "RECOVERED", creator);
                ledger.registerIdentity(recovered, itemId(stack), stack.getCount(), ownerName, ownerKey(ownerName));
                if (ownerName != null) ledger.setCreatorName(existing.toString(), ownerName);
            }
            return existing;
        }
        return assignIdentity(stack, source, creator, ownerName);
    }

    public UUID assignIdentity(ItemStack stack, String source, UUID creator, String ownerName) {
        if (stack.isEmpty()) return null;
        UUID uid = UUID.randomUUID();
        ItemUidComponent.set(stack, uid);
        ItemIdentity identity = ItemIdentity.create(uid, source, creator);
        String ownerKey = ownerKey(ownerName);
        ledger.registerIdentity(identity, itemId(stack), stack.getCount(), ownerName, ownerKey);
        if (ownerName != null) {
            ledger.setCreatorName(identity.uidString(), ownerName);
        }
        return uid;
    }

    /** Re-identifies the child of a real partial split while retaining lineage. */
    public UUID identifySplit(UUID parentUid, ItemStack child) {
        UUID childUid = assignIdentity(child, "SPLIT", null, null);
        if (childUid == null) return null;
        noteSplit(parentUid, child.getCount());
        ledger.addParent(childUid.toString(), parentUid.toString());
        ledger.recordEvent(ItemMovementEvent.of(
                childUid.toString(), ItemAction.SPLIT, itemId(child), child.getCount(),
                null, parentUid.toString(), childUid.toString(), "unattributed"));
        return childUid;
    }

    /** Location key for an owner name; null-safe for unattributed (ground-spawned) stacks. */
    public static String ownerKey(String ownerName) {
        return ownerName == null ? "unattributed" : "player:" + ownerName;
    }

    public UUID getIdentity(ItemStack stack) {
        return ItemUidComponent.get(stack);
    }

    public boolean hasIdentity(ItemStack stack) {
        return ItemUidComponent.has(stack);
    }

    public void removeIdentity(ItemStack stack, String status) {
        UUID uid = ItemUidComponent.get(stack);
        if (uid != null) {
            ledger.setStatus(uid.toString(), status);
            ItemUidComponent.remove(stack);
        }
    }

    public static String itemId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "minecraft:empty";
        Identifier key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return key == null ? "minecraft:unknown" : key.toString();
    }
}
