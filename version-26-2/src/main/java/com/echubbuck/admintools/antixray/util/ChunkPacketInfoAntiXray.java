package com.echubbuck.admintools.antixray.util;

import com.echubbuck.admintools.antixray.AntiXray;
import com.echubbuck.admintools.antixray.interfaces.IChunkPacket;
import com.echubbuck.admintools.antixray.util.controller.ChunkPacketBlockControllerAntiXray;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;

public final class ChunkPacketInfoAntiXray extends ChunkPacketInfo<BlockState> implements Runnable {

    private final ChunkPacketBlockControllerAntiXray chunkPacketBlockControllerAntiXray;
    private ChunkAccess[] nearbyChunks;

    public ChunkPacketInfoAntiXray(ClientboundLevelChunkWithLightPacket chunkPacket, LevelChunk chunk, ChunkPacketBlockControllerAntiXray chunkPacketBlockControllerAntiXray) {
        super(chunkPacket, chunk);
        this.chunkPacketBlockControllerAntiXray = chunkPacketBlockControllerAntiXray;
    }

    public ChunkAccess[] getNearbyChunks() {
        return nearbyChunks;
    }

    public void setNearbyChunks(ChunkAccess... nearbyChunks) {
        this.nearbyChunks = nearbyChunks;
    }

    @Override
    public void run() {
        try {
            chunkPacketBlockControllerAntiXray.obfuscate(this);
        } catch (RuntimeException e) {
            AntiXray.LOGGER.error("Failed to obfuscate chunk {}; its ores may be visible", getChunk().getPos(), e);
        } finally {
            // An unreleased packet would block everything queued behind it for this player.
            ((IChunkPacket) (Object) getChunkPacket()).antixray$setReady(true);
        }
    }
}
