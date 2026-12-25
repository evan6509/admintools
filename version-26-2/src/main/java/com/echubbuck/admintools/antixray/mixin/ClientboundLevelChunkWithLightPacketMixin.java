package com.echubbuck.admintools.antixray.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.echubbuck.admintools.antixray.interfaces.IChunkPacket;
import com.echubbuck.admintools.antixray.interfaces.IClientboundChunkBatchStartPacket;
import com.echubbuck.admintools.antixray.util.Arguments;
import com.echubbuck.admintools.antixray.util.ChunkPacketInfo;
import com.echubbuck.admintools.antixray.util.Util;
import com.echubbuck.admintools.antixray.util.controller.ChunkPacketBlockController;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.BitSet;

@Mixin(ClientboundLevelChunkWithLightPacket.class)
public abstract class ClientboundLevelChunkWithLightPacketMixin implements IChunkPacket {

    /** Volatile so that the thread sending the packet also sees the obfuscated chunk data. */
    @Unique
    private volatile boolean antixray$ready;

    @Unique
    IClientboundChunkBatchStartPacket antixray$batchStartPacket;

    @WrapOperation(
        method = "<init>(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/world/level/lighting/LevelLightEngine;Ljava/util/BitSet;Ljava/util/BitSet;)V",
        at = @At(
            value = "NEW",
            target = "(Lnet/minecraft/world/level/chunk/LevelChunk;)Lnet/minecraft/network/protocol/game/ClientboundLevelChunkPacketData;"
        )
    )
    public ClientboundLevelChunkPacketData setChunkPacketInfoArgument(
        LevelChunk chunk, Operation<ClientboundLevelChunkPacketData> original,
        @Share("controller") LocalRef<ChunkPacketBlockController> controllerLocalRef,
        @Share("chunkPacketInfo") LocalRef<ChunkPacketInfo<BlockState>> chunkPacketInfoLocalRef
    ) {
        final ChunkPacketBlockController controller;
        if (Arguments.BATCH_START_PACKET.isBound() && Arguments.PACKET_LISTENER.isBound()) {
            this.antixray$batchStartPacket = Arguments.BATCH_START_PACKET.get();
            var packetListener = Arguments.PACKET_LISTENER.get();
            controller = Util.getBlockController(packetListener.player);

        } else {
            // Chunk packets may not have the packet listener argument, if they are manually sent by other mods
            controller = Util.getBlockController(chunk.getLevel());
        }
        final ChunkPacketInfo<BlockState> packetInfo = controller.getChunkPacketInfo((ClientboundLevelChunkWithLightPacket) (Object) this, chunk);

        controllerLocalRef.set(controller);
        chunkPacketInfoLocalRef.set(packetInfo);

        return ScopedValue.where(Arguments.PACKET_INFO, packetInfo).call(() -> original.call(chunk));
    }

    @Inject(
        method = "<init>(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/world/level/lighting/LevelLightEngine;Ljava/util/BitSet;Ljava/util/BitSet;)V",
        at = @At("TAIL")
    )
    public void modifyBlocks(
        LevelChunk chunk, LevelLightEngine levelLightEngine, BitSet bitSet, BitSet bitSet2, CallbackInfo ci,
        @Share("controller") LocalRef<ChunkPacketBlockController> controllerLocalRef,
        @Share("chunkPacketInfo") LocalRef<ChunkPacketInfo<BlockState>> chunkPacketInfoLocalRef
    ) {
        controllerLocalRef.get().modifyBlocks((ClientboundLevelChunkWithLightPacket) (Object) this, chunkPacketInfoLocalRef.get());
    }

    @Inject(
        method = "<init>(Lnet/minecraft/network/RegistryFriendlyByteBuf;)V",
        at = @At("TAIL")
    )
    public void markReady(RegistryFriendlyByteBuf registryFriendlyByteBuf, CallbackInfo ci) {
        this.antixray$ready = true;
    }

    @Override
    public boolean isAntixray$ready() {
        return antixray$ready;
    }

    @Override
    public void antixray$setReady(boolean antixray$ready) {
        this.antixray$ready = antixray$ready;
        if (antixray$batchStartPacket != null) {
            // Chunk packets may not have a batch start packet, if they are manually sent by other mods
            antixray$batchStartPacket.antixray$notifyChunkReady();
        }
    }


}
