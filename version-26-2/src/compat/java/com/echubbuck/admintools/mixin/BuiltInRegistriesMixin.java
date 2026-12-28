package com.echubbuck.admintools.mixin;

import com.echubbuck.admintools.identity.ItemUidComponent;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BuiltInRegistries.class)
public abstract class BuiltInRegistriesMixin {

    @Inject(method = "freeze", at = @At("HEAD"))
    private static void admintools$registerLegacyUid(CallbackInfo ci) {
        // Fabric freezes built-in registries after mod initialization. Appending the legacy
        // type here lets registry sync omit its raw ID without leaving a hole on the client.
        Registry.register(BuiltInRegistries.DATA_COMPONENT_TYPE, ItemUidComponent.LEGACY_ID,
                ItemUidComponent.LEGACY_TYPE);
    }
}
