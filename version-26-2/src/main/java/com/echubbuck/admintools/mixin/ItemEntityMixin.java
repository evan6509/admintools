package com.echubbuck.admintools.mixin;

import com.echubbuck.admintools.AdminToolsMod;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.Inventory;
import org.spongepowered.asm.mixin.injection.Redirect;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemEntity.class)
public abstract class ItemEntityMixin {

    @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(
            method = "merge(Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/item/ItemEntity;merge(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;I)Lnet/minecraft/world/item/ItemStack;"))
    private static ItemStack admintools$merge(ItemStack receiver, ItemStack donor, int limit,
            com.llamalad7.mixinextras.injector.wrapoperation.Operation<ItemStack> merge) {
        var sink = AdminToolsMod.getItemEventSink();
        if (sink == null) return merge.call(receiver, donor, limit);
        var uid = sink.identityManager().ensureIdentity(donor, "UNKNOWN", null, null);
        int before = donor.getCount();
        ItemStack result = merge.call(receiver, donor, limit);
        sink.groundMerge(uid, result, donor.getCount(), before - donor.getCount());
        return result;
    }

    @Inject(method = "tick", at = @At(value = "INVOKE", ordinal = 1,
            target = "Lnet/minecraft/world/entity/item/ItemEntity;discard()V"))
    private void admintools$despawn(CallbackInfo ci) {
        var sink = AdminToolsMod.getItemEventSink();
        if (sink != null) sink.destroyed(((ItemEntity) (Object) this).getItem());
    }

    @Inject(method = "hurtServer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/item/ItemEntity;discard()V"))
    private void admintools$destroy(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> ci) {
        var sink = AdminToolsMod.getItemEventSink();
        if (sink != null) sink.destroyed(((ItemEntity) (Object) this).getItem());
    }

    @Redirect(method = "playerTouch", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/player/Inventory;add(Lnet/minecraft/world/item/ItemStack;)Z"))
    private boolean admintools$insertAndRecordPickup(Inventory inventory, ItemStack stack, Player player) {
        if (AdminToolsMod.getItemEventSink() == null) return inventory.add(stack);
        return AdminToolsMod.getItemEventSink().addPickedUpStack(player, stack);
    }
}
