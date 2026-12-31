package com.echubbuck.admintools.mixin;

import com.echubbuck.admintools.AdminToolsMod;
import com.echubbuck.admintools.identity.ItemUidComponent;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.UUID;

/** Account for tracked ingredients only when vanilla actually takes a crafting result. */
@Mixin(ResultSlot.class)
public abstract class ResultSlotMixin {
    @Unique private UUID admintools$shiftCraftedUid;

    // Shift-click moves the result before onTake, which then receives an empty stack.
    @Inject(method = "onQuickCraft(Lnet/minecraft/world/item/ItemStack;I)V", at = @At("HEAD"))
    private void admintools$rememberOutput(ItemStack picked, int count, CallbackInfo ci) {
        admintools$shiftCraftedUid = ItemUidComponent.get(picked);
    }

    @Inject(method = "onTake", at = @At("RETURN"))
    private void admintools$clearOutput(Player player, ItemStack result, CallbackInfo ci) {
        admintools$shiftCraftedUid = null;
    }

    @WrapOperation(method = "onTake", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/CraftingContainer;removeItem(II)Lnet/minecraft/world/item/ItemStack;"),
            allow = 1)
    private ItemStack admintools$consumeIngredient(CraftingContainer grid, int slot, int count,
            Operation<ItemStack> original, Player player, ItemStack result, @Local(name = "replacement") ItemStack replacement) {
        UUID source = ItemUidComponent.get(grid.getItem(slot));
        ItemStack removed = original.call(grid, slot, count);
        var sink = AdminToolsMod.getItemEventSink();
        // A recipe can return the input itself as a remainder or carry it into the result.
        if (sink != null && source != null && !removed.isEmpty() && !source.equals(admintools$shiftCraftedUid)
                && !source.equals(ItemUidComponent.get(replacement)) && !source.equals(ItemUidComponent.get(result))) {
            sink.onIngredientConsumed(player, source, removed, grid.getItem(slot).getCount());
        }
        return removed;
    }
}
