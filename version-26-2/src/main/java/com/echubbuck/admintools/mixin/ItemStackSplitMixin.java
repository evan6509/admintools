package com.echubbuck.admintools.mixin;

import com.echubbuck.admintools.AdminToolsMod;
import com.echubbuck.admintools.identity.ItemUidComponent;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.UUID;

/** Gives a partial split its own identity at the operation that creates it. */
@Mixin(ItemStack.class)
public abstract class ItemStackSplitMixin {

    @Inject(method = "consume", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;shrink(I)V"))
    private void admintools$consume(int amount, net.minecraft.world.entity.LivingEntity entity,
                                    org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        var tracker = AdminToolsMod.getItemMovementTracker();
        ItemStack stack = (ItemStack) (Object) this;
        var uid = ItemUidComponent.get(stack);
        if (tracker != null && uid != null && entity instanceof net.minecraft.server.level.ServerPlayer)
            tracker.noteConsumption(uid.toString(), Math.min(amount, stack.getCount()));
    }

    @Inject(method = "split", at = @At("RETURN"))
    private void admintools$identifySplit(int amount, CallbackInfoReturnable<ItemStack> cir) {
        ItemStack parent = (ItemStack) (Object) this;
        ItemStack child = cir.getReturnValue();
        // A full-stack move empties the source and must preserve its identity.
        if (parent.isEmpty() || child == null || child.isEmpty()) return;
        UUID parentUid = ItemUidComponent.get(parent);
        if (parentUid == null || AdminToolsMod.getItemIdentityManager() == null) return;
        AdminToolsMod.getItemIdentityManager().identifySplit(parentUid, child);
    }
}
