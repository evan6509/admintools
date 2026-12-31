package com.echubbuck.admintools.antixray.mixin;

import com.echubbuck.admintools.antixray.interfaces.ILevel;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin implements ILevel {
    // The constructor parameters vary by release. Only the completed level is needed.
    @Inject(method = "<init>", at = @At("TAIL"))
    private void antixray$onInit(CallbackInfo ci) {
        initValues();
    }
}
