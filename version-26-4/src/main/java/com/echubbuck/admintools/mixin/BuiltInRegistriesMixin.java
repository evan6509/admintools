package com.echubbuck.admintools.mixin;

import com.echubbuck.admintools.identity.ItemUidComponent;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.BuiltinRegistryBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BuiltinRegistryBuilder.class)
public abstract class BuiltInRegistriesMixin {
    @Inject(method = "freeze", at = @At("HEAD"))
    private void admintools$registerLegacyUid(CallbackInfo ci) {
        // Only the built-in root contains DATA_COMPONENT_TYPE. Append our legacy
        // entry after mod registration so omitting it from sync leaves IDs dense.
        if (((BuiltinRegistryBuilder) (Object) this).build() != BuiltInRegistries.REGISTRY) return;
        Registry.register(BuiltInRegistries.DATA_COMPONENT_TYPE, ItemUidComponent.LEGACY_ID,
                ItemUidComponent.LEGACY_TYPE);
    }
}
