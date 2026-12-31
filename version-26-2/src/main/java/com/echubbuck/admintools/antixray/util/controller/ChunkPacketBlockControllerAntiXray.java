package com.echubbuck.admintools.antixray.util.controller;

import it.unimi.dsi.fastutil.objects.Object2BooleanOpenHashMap;
import com.echubbuck.admintools.antixray.AntiXray;
import com.echubbuck.admintools.antixray.interfaces.IChunkPacket;
import com.echubbuck.admintools.antixray.util.BitStorageReader;
import com.echubbuck.admintools.antixray.util.BitStorageWriter;
import com.echubbuck.admintools.antixray.util.ChunkPacketInfo;
import com.echubbuck.admintools.antixray.util.ChunkPacketInfoAntiXray;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.*;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.util.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntSupplier;

public abstract class ChunkPacketBlockControllerAntiXray implements ChunkPacketBlockController {

    protected static final Palette<BlockState> GLOBAL_BLOCKSTATE_PALETTE = new GlobalPalette<>(Block.BLOCK_STATE_REGISTRY);
    private static final LevelChunkSection EMPTY_SECTION = null;
    private static final ThreadLocal<boolean[]> SOLID = ThreadLocal.withInitial(() -> new boolean[Block.BLOCK_STATE_REGISTRY.size()]);
    private static final ThreadLocal<boolean[]> OBFUSCATE = ThreadLocal.withInitial(() -> new boolean[Block.BLOCK_STATE_REGISTRY.size()]);
    // These boolean arrays represent chunk layers, true means don't obfuscate, false means obfuscate
    private static final ThreadLocal<boolean[][]> CURRENT = ThreadLocal.withInitial(() -> new boolean[16][16]);
    private static final ThreadLocal<boolean[][]> NEXT = ThreadLocal.withInitial(() -> new boolean[16][16]);
    private static final ThreadLocal<boolean[][]> NEXT_NEXT = ThreadLocal.withInitial(() -> new boolean[16][16]);
    protected final int maxBlockHeight;
    private final int maxBlockHeightUpdatePosition;
    private final int updateRadius;
    private final boolean usePermission;
    private final Object2BooleanOpenHashMap<BlockState> solidGlobal = new Object2BooleanOpenHashMap<>(Block.BLOCK_STATE_REGISTRY.size());
    private final Object2BooleanOpenHashMap<BlockState> obfuscateGlobal = new Object2BooleanOpenHashMap<>(Block.BLOCK_STATE_REGISTRY.size());

    // Actually these fields should be variables inside the obfuscate method but in sync mode or with SingleThreadExecutor in async mode it's okay (even without ThreadLocal)
    // If an ExecutorService with multiple threads is used, ThreadLocal must be used here
    private final ThreadLocal<int[]> presetBlockStateBits = ThreadLocal.withInitial(() -> new int[getPresetBlockStatesLength()]);

    protected ChunkPacketBlockControllerAntiXray(Level level, Set<Block> toObfuscate, int maxBlockHeight, int updateRadius, boolean lavaObscures, boolean usePermission) {
        this.maxBlockHeight = maxBlockHeight;
        this.updateRadius = updateRadius;
        this.usePermission = usePermission;

        for (Block block : toObfuscate) {
            // Don't obfuscate air because air causes unnecessary block updates and causes block updates to fail in the void
            if (!block.defaultBlockState().isAir()) {
                // Replace all block states of a specified block
                for (BlockState blockState : block.getStateDefinition().getPossibleStates()) {
                    obfuscateGlobal.put(blockState, true);
                }
            }
        }

        EmptyLevelChunk emptyChunk = new EmptyLevelChunk(level, new ChunkPos(0, 0), level.registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS));

        Block.BLOCK_STATE_REGISTRY.iterator().forEachRemaining((blockState) -> {
                solidGlobal.put(blockState, isSolid(emptyChunk, blockState, lavaObscures));
            }
        );

        this.maxBlockHeightUpdatePosition = maxBlockHeight + updateRadius - 1;

    }

    @Override
    public boolean shouldModify(ServerPlayer player) {
        return !this.usePermission || (!player.permissions().hasPermission(new Permission.HasCommandLevel(PermissionLevel.OWNERS)) && !AntiXray.INSTANCE.hasBypassPermission(player));
    }

    @Override
    public ChunkPacketInfoAntiXray getChunkPacketInfo(ClientboundLevelChunkWithLightPacket chunkPacket, LevelChunk chunk) {
        // Return a new instance to collect data and objects in the right state while creating the chunk packet for thread safe access later
        return new ChunkPacketInfoAntiXray(chunkPacket, chunk, this);
    }

    @Override
    public void onBlockChange(ServerLevel level, BlockPos blockPos, BlockState newBlockState, BlockState oldBlockState, int flags, int maxUpdateDepth) {
        if (oldBlockState != null && solidGlobal.getOrDefault(oldBlockState, false) && !solidGlobal.getOrDefault(newBlockState, false) && blockPos.getY() <= maxBlockHeightUpdatePosition) {
            updateNearbyBlocks(level, blockPos);
        }
    }

    @Override
    public void modifyBlocks(ClientboundLevelChunkWithLightPacket chunkPacket, ChunkPacketInfo<BlockState> chunkPacketInfo) {
        if (!(chunkPacketInfo instanceof ChunkPacketInfoAntiXray antiXrayInfo)) {
            ((IChunkPacket) (Object) chunkPacket).antixray$setReady(true);
            return;
        }

        try {
            prepare(chunkPacket, antiXrayInfo);
        } catch (RuntimeException failure) {
            antiXrayInfo.complete();
            AntiXray.LOGGER.error("Failed to prepare chunk obfuscation", failure);
        }
    }

    private void prepare(ClientboundLevelChunkWithLightPacket chunkPacket, ChunkPacketInfoAntiXray antiXrayInfo) {
        if (antiXrayInfo.getChunk().getLevel() instanceof ServerLevel serverLevel) {
            if (!serverLevel.getServer().isSameThread()) {
                antiXrayInfo.dispatch(serverLevel.getServer(), () -> modifyBlocks(chunkPacket, antiXrayInfo));
                return;
            }
        }

        LevelChunk chunk = antiXrayInfo.getChunk();
        int x = chunk.getPos().x();
        int z = chunk.getPos().z();
        ServerChunkCache chunkCache = ((ServerLevel) chunk.getLevel()).getChunkSource();
        ChunkAccess[] neighbors = {
            getChunkAccess(chunkCache, x - 1, z),
            getChunkAccess(chunkCache, x + 1, z),
            getChunkAccess(chunkCache, x, z - 1),
            getChunkAccess(chunkCache, x, z + 1)
        };
        // Only the six touching faces can affect the captured packet. No live
        // section or mutable palette is consulted by the worker.
        for (int i = 0; i < chunk.getSectionsCount(); i++) {
            if (!antiXrayInfo.isWritten(i) || antiXrayInfo.getPresetValues(i) == null) continue;
            boolean[][] faces = new boolean[6][256];
            for (int side = 0; side < 6; side++) {
                int index = i + (side == 4 ? -1 : side == 5 ? 1 : 0);
                ChunkAccess source = side < 4 ? neighbors[side] : chunk;
                LevelChunkSection section = source == null || index < 0 || index >= source.getSectionsCount()
                        ? null : source.getSections()[index];
                for (int row = 0; row < 16; row++) {
                    for (int col = 0; col < 16; col++) {
                        int bx = side == 0 ? 15 : side == 1 ? 0 : col;
                        int by = side == 4 ? 15 : side == 5 ? 0 : row;
                        int bz = side == 2 ? 15 : side == 3 ? 0 : side < 2 ? col : row;
                        faces[side][row * 16 + col] = isTransparent(section, bx, by, bz);
                    }
                }
            }
            antiXrayInfo.setFaces(i, faces);
        }
        antiXrayInfo.dispatch(Util.backgroundExecutor(), antiXrayInfo);
    }

    private ChunkAccess getChunkAccess(ServerChunkCache chunkCache, int chunkX, int chunkZ) {
        ChunkHolder chunkHolder = chunkCache.getVisibleChunkIfPresent(ChunkPos.pack(chunkX, chunkZ));
        if (chunkHolder != null) {
            ChunkAccess chunkAccess = chunkHolder.getLatestChunk();
            if (chunkAccess != null) {
                return chunkAccess;
            } else {
                AntiXray.LOGGER.warn("Chunk at [{}, {}] not available, falling back to getChunk", chunkX, chunkZ);
            }
        } else {
            AntiXray.LOGGER.warn("Chunk at [{}, {}] not visible, falling back to getChunk", chunkX, chunkZ);
        }
        // Slow fallback
        return chunkCache.getChunk(chunkX, chunkZ, ChunkStatus.LIGHT, true);
    }

    @Override
    public void onPlayerLeftClickBlock(ServerPlayerGameMode serverPlayerGameMode, BlockPos blockPos, ServerboundPlayerActionPacket.Action action, Direction direction, int worldHeight) {
        if (blockPos.getY() <= maxBlockHeightUpdatePosition) {
            updateNearbyBlocks(serverPlayerGameMode.level, blockPos);
        }
    }

    private void updateNearbyBlocks(ServerLevel level, BlockPos blockPos) {
        for (int i = 0; i <= updateRadius; i++) {
            updateNearbyBlocks2d(level, blockPos.above(updateRadius - i), i);
        }
        for (int i = 0; i < updateRadius; i++) {
            updateNearbyBlocks2d(level, blockPos.below(updateRadius - i), i);
        }
    }

    private void updateNearbyBlocks2d(ServerLevel level, BlockPos blockPos, int diamondSize) {
        for (int i = 0; i <= diamondSize; i++) {
            for (int j = 0; j < 2 * i + 1; j++) {
                updateBlock(level, blockPos.offset(diamondSize - i, 0, j - i));
            }
        }
        for (int i = 0; i < diamondSize; i++) {
            for (int j = 0; j < 2 * i + 1; j++) {
                updateBlock(level, blockPos.offset(-diamondSize + i, 0, j - i));
            }
        }
    }

    protected abstract int getPresetBlockStatesLength();

    protected abstract int[] getPresetBlockStateBits(Level level, int bottomBlockY);

    private void updateBlock(ServerLevel level, BlockPos pos) {
        LevelChunk chunk = level.getChunkSource().getChunk(pos.getX() >> 4, pos.getZ() >> 4, false);
        if (chunk != null && obfuscateGlobal.getOrDefault(chunk.getBlockState(pos), false)) {
            level.getChunkSource().blockChanged(pos);
        }
    }

    public void obfuscate(ChunkPacketInfoAntiXray chunkPacketInfoAntiXray) {
        int[] presetBlockStateBits = this.presetBlockStateBits.get();
        boolean[] solid = SOLID.get();
        boolean[] obfuscate = OBFUSCATE.get();
        boolean[][] current = CURRENT.get();
        boolean[][] next = NEXT.get();
        boolean[][] nextNext = NEXT_NEXT.get();
        // bitStorageReader, bitStorageWriter and nearbyChunkSections could also be reused (with ThreadLocal if necessary) but it's not worth it
        BitStorageReader bitStorageReader = new BitStorageReader();
        BitStorageWriter bitStorageWriter = new BitStorageWriter();

        LevelChunk chunk = chunkPacketInfoAntiXray.getChunk();
        Level level = chunk.getLevel();
        int maxChunkSectionIndex = Math.min((maxBlockHeight >> 4) - chunk.getMinSectionY(), chunk.getSectionsCount() - 1);
        bitStorageReader.setBuffer(chunkPacketInfoAntiXray.getBuffer());
        bitStorageWriter.setBuffer(chunkPacketInfoAntiXray.getBuffer());

        for (int chunkSectionIndex = 0; chunkSectionIndex <= maxChunkSectionIndex; chunkSectionIndex++) {
            if (chunkPacketInfoAntiXray.isWritten(chunkSectionIndex) && chunkPacketInfoAntiXray.getPresetValues(chunkSectionIndex) != null) {
                boolean[][] faces = chunkPacketInfoAntiXray.faces(chunkSectionIndex);
                int[] presetBlockStateBitsTemp;

                if (chunkPacketInfoAntiXray.getPalette(chunkSectionIndex) instanceof GlobalPalette) {
                    presetBlockStateBitsTemp = getPresetBlockStateBits(level, (chunkSectionIndex + chunk.getMinSectionY()) << 4);
                } else {
                    BlockState[] presetBlockStates = chunkPacketInfoAntiXray.getPresetValues(chunkSectionIndex);
                    // Sections loaded before a configuration reload keep the previous mode's presets
                    presetBlockStateBitsTemp = presetBlockStates.length == presetBlockStateBits.length
                        ? presetBlockStateBits : new int[presetBlockStates.length];

                    for (int i = 0; i < presetBlockStateBitsTemp.length; i++) {
                        // Resolve against the packet-local palette copy.
                        presetBlockStateBitsTemp[i] = chunkPacketInfoAntiXray.getPalette(chunkSectionIndex).idFor(presetBlockStates[i], PaletteResize.noResizeExpected());
                    }
                }
                int numberOfBlocks = presetBlockStateBitsTemp.length;

                bitStorageWriter.setIndex(chunkPacketInfoAntiXray.getIndex(chunkSectionIndex));

                // Check if the chunk section below was not obfuscated
                if (chunkSectionIndex == 0 || !chunkPacketInfoAntiXray.isWritten(chunkSectionIndex - 1) || chunkPacketInfoAntiXray.getPresetValues(chunkSectionIndex - 1) == null) {
                    // If so, initialize some stuff
                    bitStorageReader.setBits(chunkPacketInfoAntiXray.getBits(chunkSectionIndex));
                    bitStorageReader.setIndex(chunkPacketInfoAntiXray.getIndex(chunkSectionIndex));
                    readPalette(chunkPacketInfoAntiXray.getPalette(chunkSectionIndex), solid, solidGlobal);
                    readPalette(chunkPacketInfoAntiXray.getPalette(chunkSectionIndex), obfuscate, obfuscateGlobal);
                    // Read the blocks of the upper layer of the chunk section below if it exists
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            current[z][x] = true;
                            next[z][x] = faces[4][z * 16 + x];
                        }
                    }

                    // Abuse the obfuscateLayer method to read the blocks of the first layer of the current chunk section
                    bitStorageWriter.setBits(0);
                    obfuscateLayer(-1, bitStorageReader, bitStorageWriter, solid, obfuscate, presetBlockStateBitsTemp, current, next, nextNext, null, layerIntSupplier(numberOfBlocks));
                }

                bitStorageWriter.setBits(chunkPacketInfoAntiXray.getBits(chunkSectionIndex));

                // Obfuscate all layers of the current chunk section except the upper one
                for (int y = 0; y < 15; y++) {
                    boolean[][] temp = current;
                    current = next;
                    next = nextNext;
                    nextNext = temp;
                    obfuscateLayer(y, bitStorageReader, bitStorageWriter, solid, obfuscate, presetBlockStateBitsTemp, current, next, nextNext, faces, layerIntSupplier(numberOfBlocks));
                }

                // Check if the chunk section above doesn't need obfuscation
                if (chunkSectionIndex == maxChunkSectionIndex || !chunkPacketInfoAntiXray.isWritten(chunkSectionIndex + 1) || chunkPacketInfoAntiXray.getPresetValues(chunkSectionIndex + 1) == null) {
                    // If so, obfuscate the upper layer of the current chunk section by reading blocks of the first layer from the chunk section above if it exists
                    if (chunkSectionIndex != chunk.getSectionsCount() - 1) {
                        boolean[][] temp = current;
                        current = next;
                        next = nextNext;
                        nextNext = temp;

                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                if (faces[5][z * 16 + x]) {
                                    current[z][x] = true;
                                }
                            }
                        }

                        // There is nothing to read anymore
                        bitStorageReader.setBits(0);
                        solid[0] = true;
                        obfuscateLayer(15, bitStorageReader, bitStorageWriter, solid, obfuscate, presetBlockStateBitsTemp, current, next, nextNext, faces, layerIntSupplier(numberOfBlocks));
                    }
                } else {
                    // If not, initialize the reader and other stuff for the chunk section above to obfuscate the upper layer of the current chunk section
                    bitStorageReader.setBits(chunkPacketInfoAntiXray.getBits(chunkSectionIndex + 1));
                    bitStorageReader.setIndex(chunkPacketInfoAntiXray.getIndex(chunkSectionIndex + 1));
                    readPalette(chunkPacketInfoAntiXray.getPalette(chunkSectionIndex + 1), solid, solidGlobal);
                    readPalette(chunkPacketInfoAntiXray.getPalette(chunkSectionIndex + 1), obfuscate, obfuscateGlobal);
                    boolean[][] temp = current;
                    current = next;
                    next = nextNext;
                    nextNext = temp;
                    obfuscateLayer(15, bitStorageReader, bitStorageWriter, solid, obfuscate, presetBlockStateBitsTemp, current, next, nextNext, faces, layerIntSupplier(numberOfBlocks));
                }

                bitStorageWriter.flush();
            }
        }
    }

    private void obfuscateLayer(int y, BitStorageReader bitStorageReader, BitStorageWriter bitStorageWriter, boolean[] solid, boolean[] obfuscate, int[] presetBlockStateBits, boolean[][] current, boolean[][] next, boolean[][] nextNext, boolean[][] faces, IntSupplier random) {
        int bits;
        for (int z = 0; z <= 15; z++) {
            for (int x = 0; x <= 15; x++) {
                bits = bitStorageReader.read();
                if (nextNext[z][x] = !solid[bits]) {
                    bitStorageWriter.skip();
                    if (x > 0) next[z][x - 1] = true;
                    if (x < 15) next[z][x + 1] = true;
                    if (z > 0) next[z - 1][x] = true;
                    if (z < 15) next[z + 1][x] = true;
                } else {
                    // Check neighbouring chunks
                    boolean negX = x == 0 && (faces == null || faces[0][y * 16 + z]);
                    boolean posX = x == 15 && (faces == null || faces[1][y * 16 + z]);
                    boolean negZ = z == 0 && (faces == null || faces[2][y * 16 + x]);
                    boolean posZ = z == 15 && (faces == null || faces[3][y * 16 + x]);
                    if (current[z][x] || negX || posX || negZ || posZ) {
                        bitStorageWriter.skip();
                    } else {
                        bitStorageWriter.write(presetBlockStateBits[random.getAsInt()]);
                    }
                }
                if (!obfuscate[bits]) {
                    next[z][x] = true;
                }
            }
        }
    }

    private boolean isTransparent(LevelChunkSection chunkSection, int x, int y, int z) {
        if (chunkSection == EMPTY_SECTION) {
            return true;
        }

        return !solidGlobal.getOrDefault(chunkSection.getBlockState(x, y, z), false);
    }

    private void readPalette(Palette<BlockState> palette, boolean[] temp, Object2BooleanOpenHashMap<BlockState> global) {
        for (int i = 0; i < palette.getSize(); i++) temp[i] = global.getOrDefault(palette.valueFor(i), false);
    }

    public IntSupplier layerIntSupplier(int numberOfBlocks) {
        return numberOfBlocks == 1 ? (() -> 0) : new IntSupplier() {
            private int state;

            {
                while ((state = ThreadLocalRandom.current().nextInt()) == 0) ;
            }

            @Override
            public int getAsInt() {
                // https://en.wikipedia.org/wiki/Xorshift
                state ^= state << 13;
                state ^= state >>> 17;
                state ^= state << 5;
                // https://www.pcg-random.org/posts/bounded-rands.html
                return (int) ((Integer.toUnsignedLong(state) * numberOfBlocks) >>> 32);
            }
        };
    }

    private static boolean isSolid(EmptyLevelChunk emptyChunk, BlockState blockState, boolean lavaObscures) {
        return (Block.isShapeFullBlock(blockState.getVisualShape(emptyChunk, BlockPos.ZERO, CollisionContext.empty())) && blockState.canOcclude()) || (lavaObscures && blockState == Blocks.LAVA.defaultBlockState());
        // Comparing blockState == Blocks.LAVA.defaultBlockState() instead of blockState.getBlock() == Blocks.LAVA ensures that only "stationary lava" is used
    }

}
