package com.echubbuck.admintools.mixin;

import com.echubbuck.admintools.AdminToolsMod;
import com.echubbuck.admintools.identity.ItemUidComponent;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(AbstractContainerMenu.class)
abstract class QuickCraftMixin {
    // Only the distribution write. Snapshots and ordinary copies must retain their UID.
    @WrapOperation(method = "doClick", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/world/inventory/Slot;setByPlayer(Lnet/minecraft/world/item/ItemStack;)V"))
    private void admintools$distribute(Slot slot, ItemStack proposed, Operation<Void> write) {
        var manager = AdminToolsMod.getItemIdentityManager();
        if (manager != null && !proposed.isEmpty()) {
            ItemStack existing = slot.getItem();
            var parent = ItemUidComponent.get(proposed);
            if (!existing.isEmpty()) {
                var retained = manager.ensureIdentity(existing, "OBSERVE", null, null);
                ItemUidComponent.set(proposed, retained);
                if (parent != null && !parent.equals(retained)) {
                    manager.ledger().addParent(retained.toString(), parent.toString());
                    manager.noteSplit(parent, proposed.getCount() - existing.getCount());
                }
            } else if (parent != null) manager.identifySplit(parent, proposed);
        }
        write.call(slot, proposed);
    }
}
