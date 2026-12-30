package com.echubbuck.admintools.mixin;

import com.echubbuck.admintools.AdminToolsMod;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(AbstractContainerMenu.class)
public abstract class QuickCraftMixin {
    /** Multi-slot drags create one cursor copy per slot, bypassing ItemStack.split. */
    @ModifyExpressionValue(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/ItemStack;copyWithCount(I)Lnet/minecraft/world/item/ItemStack;"),
            allow = 1)
    private ItemStack admintools$identifyDragPlacement(ItemStack placement, @Local Slot slot,
            @Local(name = "source") ItemStack source, @Local(name = "remaining") int remaining,
            @Local(argsOnly = true) Player player) {
        var sink = AdminToolsMod.getItemEventSink();
        if (sink != null) sink.onDragPlacement(player, source, slot.getItem(), placement, remaining);
        return placement;
    }

    /** A one-slot drag recurses into normal pickup. Account only for a successful placement. */
    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;doClick(IILnet/minecraft/world/inventory/ContainerInput;Lnet/minecraft/world/entity/player/Player;)V"),
            allow = 1)
    private void admintools$singleSlotDrag(AbstractContainerMenu menu, int index, int button,
            ContainerInput input, Player player, Operation<Void> original) {
        ItemStack source = menu.getCarried().copy();
        Slot slot = menu.getSlot(index);
        ItemStack before = slot.getItem().copy();
        original.call(menu, index, button, input, player);
        ItemStack placed = slot.getItem();
        int moved = placed.getCount() - before.getCount();
        ItemStack cursor = menu.getCarried();
        var sink = AdminToolsMod.getItemEventSink();
        if (sink != null && moved > 0 && moved == source.getCount() - cursor.getCount()
                && ItemStack.isSameItemSameComponents(source, placed)
                && (cursor.isEmpty() || ItemStack.isSameItemSameComponents(source, cursor))
                && (before.isEmpty() || ItemStack.isSameItemSameComponents(source, before))) {
            sink.onDragPlacement(player, cursor.isEmpty() ? source : cursor, before, placed, cursor.getCount());
        }
    }
}
