package com.echubbuck.admintools.antixray.util;

import com.echubbuck.admintools.antixray.AntiXray;
import com.echubbuck.admintools.antixray.interfaces.IChunkPacket;
import com.echubbuck.admintools.antixray.util.controller.ChunkPacketBlockControllerAntiXray;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

public final class ChunkPacketInfoAntiXray extends ChunkPacketInfo<BlockState> implements Runnable {

    private final ChunkPacketBlockControllerAntiXray chunkPacketBlockControllerAntiXray;
    private final java.util.concurrent.atomic.AtomicBoolean completed = new java.util.concurrent.atomic.AtomicBoolean();
    private final boolean[][][] faces;

    public ChunkPacketInfoAntiXray(ClientboundLevelChunkWithLightPacket chunkPacket, LevelChunk chunk, ChunkPacketBlockControllerAntiXray chunkPacketBlockControllerAntiXray) {
        super(chunkPacket, chunk);
        faces = new boolean[chunk.getSectionsCount()][][];
        this.chunkPacketBlockControllerAntiXray = chunkPacketBlockControllerAntiXray;
    }

    public void setFaces(int section, boolean[][] snapshot) { faces[section] = snapshot; }
    public boolean[][] faces(int section) { return faces[section]; }

    public void complete() {
        if (completed.compareAndSet(false, true))
            ((IChunkPacket) (Object) getChunkPacket()).antixray$setReady(true);
    }

    public void dispatch(java.util.concurrent.Executor executor, Runnable work) {
        try {
            executor.execute(work);
        } catch (RuntimeException failure) {
            complete();
            AntiXray.LOGGER.error("Failed to schedule chunk obfuscation", failure);
        }
    }

    @Override
    public void run() {
        try {
            chunkPacketBlockControllerAntiXray.obfuscate(this);
        } catch (RuntimeException e) {
            AntiXray.LOGGER.error("Failed to obfuscate chunk {}; its ores may be visible", getChunk().getPos(), e);
        } finally {
            complete();
        }
    }
}
