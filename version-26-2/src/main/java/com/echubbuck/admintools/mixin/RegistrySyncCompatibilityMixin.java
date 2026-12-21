package com.echubbuck.admintools.mixin;

import com.echubbuck.admintools.identity.ItemUidComponent;
import it.unimi.dsi.fastutil.objects.Object2IntLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Keeps the server-only legacy UID out of Fabric registry sync while preserving
 * the server's raw IDs for client-visible components.
 */
@Mixin(targets = "net.fabricmc.fabric.impl.registry.sync.RegistrySyncManager", remap = false)
public abstract class RegistrySyncCompatibilityMixin {

    @Inject(method = "createAndPopulateRegistryMap", at = @At("RETURN"), cancellable = true)
    private static void admintools$ignoreLegacyUidRegistryEntry(
            CallbackInfoReturnable<Map<Identifier, Object2IntMap<Identifier>>> cir) {
        Map<Identifier, Object2IntMap<Identifier>> registryMap = cir.getReturnValue();
        if (registryMap == null) return;

        Identifier componentRegistryId = BuiltInRegistries.DATA_COMPONENT_TYPE.key().identifier();
        Object2IntMap<Identifier> components = registryMap.get(componentRegistryId);
        if (components == null || !components.containsKey(ItemUidComponent.LEGACY_ID)) return;

        Map<Identifier, Object2IntMap<Identifier>> filtered = new LinkedHashMap<>(registryMap);
        boolean hasAnotherModdedComponent = components.keySet().stream()
                .anyMatch(id -> !Identifier.DEFAULT_NAMESPACE.equals(id.getNamespace())
                        && !ItemUidComponent.LEGACY_ID.equals(id));
        if (hasAnotherModdedComponent) {
            Object2IntMap<Identifier> visibleComponents = new Object2IntLinkedOpenHashMap<>(components);
            visibleComponents.removeInt(ItemUidComponent.LEGACY_ID);
            filtered.put(componentRegistryId, visibleComponents);
        } else {
            filtered.remove(componentRegistryId);
        }
        cir.setReturnValue(filtered.isEmpty() ? null : filtered);
    }
}
