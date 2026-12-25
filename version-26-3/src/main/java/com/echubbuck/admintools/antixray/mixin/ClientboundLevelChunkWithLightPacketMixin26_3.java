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

/**
 * 26.3 variant: the packet is a record whose chunk constructor delegates to the canonical one, so the
 * chunk data is built before {@code this} may be used.
 */
@Mixin(ClientboundLevelChunkWithLightPacket.class)
public abstract class ClientboundLevelChunkWithLightPacketMixin26_3 implements IChunkPacket {

    @Unique
    private volatile boolean antixray$ready;

    @Unique
    private IClientboundChunkBatchStartPacket antixray$batchStartPacket;

    @WrapOperation(
        method = "<init>(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/world/level/lighting/LevelLightEngine;Ljava/util/BitSet;Ljava/util/BitSet;)V",
        at = @At(
            value = "NEW",
            target = "(Lnet/minecraft/world/level/chunk/LevelChunk;)Lnet/minecraft/network/protocol/game/ClientboundLevelChunkPacketData;"
        )
    )
    private static ClientboundLevelChunkPacketData antixray$collectChunkPacketInfo(
        LevelChunk chunk, Operation<ClientboundLevelChunkPacketData> original,
        @Share("controller") LocalRef<ChunkPacketBlockController> controllerLocalRef,
        @Share("chunkPacketInfo") LocalRef<ChunkPacketInfo<BlockState>> chunkPacketInfoLocalRef
    ) {
        // Chunk packets have no listener argument if they are manually sent by other mods
        ChunkPacketBlockController controller = Arguments.PACKET_LISTENER.isBound()
            ? Util.getBlockController(Arguments.PACKET_LISTENER.get().player)
            : Util.getBlockController(chunk.getLevel());
        ChunkPacketInfo<BlockState> packetInfo = controller.getChunkPacketInfo(null, chunk);
        controllerLocalRef.set(controller);
        chunkPacketInfoLocalRef.set(packetInfo);
        return ScopedValue.where(Arguments.PACKET_INFO, packetInfo).call(() -> original.call(chunk));
    }

    /** Decoded packets, and packets other mods assemble from finished data, need no obfuscation. */
    @Inject(
        method = "<init>(IILnet/minecraft/network/protocol/game/ClientboundLevelChunkPacketData;Lnet/minecraft/network/protocol/game/ClientboundLightUpdatePacketData;)V",
        at = @At("TAIL")
    )
    private void antixray$markReady(CallbackInfo ci) {
        this.antixray$ready = true;
    }

    @Inject(
        method = "<init>(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/world/level/lighting/LevelLightEngine;Ljava/util/BitSet;Ljava/util/BitSet;)V",
        at = @At("TAIL")
    )
    private void antixray$modifyBlocks(
        LevelChunk chunk, LevelLightEngine levelLightEngine, BitSet bitSet, BitSet bitSet2, CallbackInfo ci,
        @Share("controller") LocalRef<ChunkPacketBlockController> controllerLocalRef,
        @Share("chunkPacketInfo") LocalRef<ChunkPacketInfo<BlockState>> chunkPacketInfoLocalRef
    ) {
        this.antixray$ready = false;
        this.antixray$batchStartPacket = Arguments.orNull(Arguments.BATCH_START_PACKET);
        ClientboundLevelChunkWithLightPacket self = (ClientboundLevelChunkWithLightPacket) (Object) this;
        ChunkPacketInfo<BlockState> packetInfo = chunkPacketInfoLocalRef.get();
        if (packetInfo != null) packetInfo.setChunkPacket(self);
        controllerLocalRef.get().modifyBlocks(self, packetInfo);
    }

    @Override
    public boolean isAntixray$ready() {
        return antixray$ready;
    }

    @Override
    public void antixray$setReady(boolean ready) {
        this.antixray$ready = ready;
        if (antixray$batchStartPacket != null) {
            antixray$batchStartPacket.antixray$notifyChunkReady();
        }
    }
}
