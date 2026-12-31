package com.echubbuck.admintools.test;

import com.echubbuck.admintools.AdminToolsMod;
import com.echubbuck.admintools.antixray.AntiXrayCompatibility;
import com.echubbuck.admintools.antixray.config.Config;
import com.echubbuck.admintools.antixray.config.WorldConfig;
import com.echubbuck.admintools.antixray.interfaces.ILevel;
import com.echubbuck.admintools.antixray.interfaces.IPacket;
import com.echubbuck.admintools.antixray.util.ChunkPacketInfoAntiXray;
import com.echubbuck.admintools.antixray.util.EngineMode;
import com.echubbuck.admintools.antixray.util.controller.ChunkPacketBlockControllerAntiXray;
import com.moandjiezana.toml.Toml;
import io.netty.channel.embedded.EmbeddedChannel;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket;
import net.minecraft.network.protocol.game.ClientboundChunkBatchStartPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/** Checks what a client would decode from the engine's chunk packets. */
public class AntiXrayGameTests {
    private static final String HIDE = config(1);
    private static final String OBFUSCATE = config(2);
    /** A section with only solid stone around it; Y 16 to 31. */
    private static final int SECTION_Y = 1;
    private static final BlockState STONE = Blocks.STONE.defaultBlockState();
    private static final BlockState ORE = Blocks.DIAMOND_ORE.defaultBlockState();

    @GameTest
    public void engineIsHookedOnlyWithoutAConflictingMod(GameTestHelper helper) {
        boolean hooked = (Object) helper.getLevel() instanceof ILevel level
                && level.getChunkPacketBlockController() != null;
        helper.assertTrue(hooked == AntiXrayCompatibility.active(),
                "hooked=" + hooked + " but conflicting mod is " + AntiXrayCompatibility.conflict());
        helper.succeed();
    }

    @GameTest
    public void reloadSucceedsWithOrWithoutTheEngine(GameTestHelper helper) {
        helper.assertTrue(AdminToolsMod.reloadConfiguration(helper.getLevel().getServer()), "reload failed");
        helper.succeed();
    }

    /** A reload applies to every dimension or to none, and reports failure instead of throwing. */
    @GameTest
    public void aRejectedReloadKeepsEveryDimensionsSettings(GameTestHelper helper) {
        if (skipped(helper)) return;
        MinecraftServer server = helper.getLevel().getServer();
        Path file = Path.of("config", "admintools", "antixray.toml");
        Toml previousToml = Config.toml;
        List<Object> previous = controllers(server);
        try {
            byte[] original = Files.readAllBytes(file);
            try {
                for (String invalid : List.of(
                        "[the_nether]\nenabled = \"true\"\n",
                        "[the_end]\nmaxBlockHeight = 99999999999\n",
                        "the_nether = false\n",
                        "enabled = tru\n")) {
                    Files.writeString(file, invalid);
                    helper.assertTrue(!AdminToolsMod.reloadConfiguration(server), "reload accepted: " + invalid);
                    helper.assertTrue(Config.toml == previousToml, "invalid file was published: " + invalid);
                    helper.assertTrue(controllers(server).equals(previous), "a dimension changed after: " + invalid);
                }
            } finally {
                Files.write(file, original);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        helper.assertTrue(AdminToolsMod.reloadConfiguration(server), "the restored file was rejected");
        helper.assertTrue(controllers(server).stream().noneMatch(
                controller -> controller instanceof ChunkPacketBlockControllerAntiXray && previous.contains(controller)),
                "a valid reload kept an old controller");
        helper.succeed();
    }

    /** Blindstone and other mods build chunk data without going through the vanilla send path. */
    @GameTest
    public void chunkDataBuiltByAnotherModIsLeftAlone(GameTestHelper helper) {
        LevelChunk chunk = stoneChunk(helper.getLevel(), new ChunkPos(2000, 2000));
        set(chunk, 8, 8, 8, ORE);
        var data = new ClientboundLevelChunkPacketData(chunk);
        helper.assertTrue(decode(helper.getLevel(), chunk, data).getBlockState(8, 8, 8) == ORE,
                "directly built chunk data was changed");
        helper.succeed();
    }

    @GameTest
    public void packagedConfigurationIsOnByDefault(GameTestHelper helper) {
        if (skipped(helper)) return;
        try (var packaged = AntiXrayGameTests.class.getResourceAsStream("/antixray.toml")) {
            Toml defaults = new Toml().read(packaged);
            var overworld = new WorldConfig(Level.OVERWORLD.identifier(), defaults);
            var nether = new WorldConfig(Level.NETHER.identifier(), defaults);
            helper.assertTrue(overworld.enabled && overworld.engineMode == EngineMode.OBFUSCATE_LAYER
                    && overworld.hiddenBlocks.contains(Blocks.DIAMOND_ORE), "Overworld default is not mode 3");
            helper.assertTrue(nether.enabled && nether.engineMode == EngineMode.HIDE
                    && nether.hiddenBlocks.contains(Blocks.ANCIENT_DEBRIS), "Nether default is not mode 1");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        helper.succeed();
    }

    @GameTest
    public void buriedOreIsHiddenAndExposedOreIsSent(GameTestHelper helper) {
        if (skipped(helper)) return;
        ServerLevel level = helper.getLevel();
        withConfig(level, HIDE, () -> {
            LevelChunk chunk = stoneChunk(level, new ChunkPos(2010, 2000));
            set(chunk, 4, 8, 4, ORE);
            set(chunk, 10, 8, 10, ORE);
            set(chunk, 10, 9, 10, Blocks.AIR.defaultBlockState());
            set(chunk, 4, 8, 12, Blocks.GOLD_BLOCK.defaultBlockState());
            LevelChunkSection seen = send(helper, level, chunk);
            helper.assertTrue(seen.getBlockState(4, 8, 4) == STONE, "buried ore was sent to the client");
            helper.assertTrue(seen.getBlockState(10, 8, 10) == ORE, "ore next to air was hidden");
            helper.assertTrue(seen.getBlockState(4, 8, 12).is(Blocks.GOLD_BLOCK), "an unlisted block was changed");
            helper.assertTrue(section(chunk).getBlockState(4, 8, 4) == ORE, "the real world was modified");
        });
        helper.succeed();
    }

    @GameTest
    public void oreOnAChunkBorderUsesTheNeighbouringChunk(GameTestHelper helper) {
        if (skipped(helper)) return;
        ServerLevel level = helper.getLevel();
        withConfig(level, HIDE, () -> {
            ChunkPos pos = new ChunkPos(2020, 2000);
            LevelChunk chunk = stoneChunk(level, pos);
            LevelChunk west = level.getChunk(pos.x() - 1, pos.z());
            fill(west);
            set(west, 15, 8, 5, Blocks.AIR.defaultBlockState());
            set(chunk, 0, 8, 5, ORE);
            set(chunk, 0, 8, 10, ORE);
            LevelChunkSection seen = send(helper, level, chunk);
            helper.assertTrue(seen.getBlockState(0, 8, 5) == ORE, "ore exposed across the border was hidden");
            helper.assertTrue(seen.getBlockState(0, 8, 10) == STONE, "ore buried across the border was sent");
        });
        helper.succeed();
    }

    /** Chunks loaded before a reload keep the replacement blocks of the previous mode. */
    @GameTest
    public void changingModeOnReloadStillDeliversLoadedChunks(GameTestHelper helper) {
        if (skipped(helper)) return;
        ServerLevel level = helper.getLevel();
        LevelChunk[] chunk = new LevelChunk[1];
        withConfig(level, HIDE, () -> {
            chunk[0] = stoneChunk(level, new ChunkPos(2030, 2000));
            set(chunk[0], 8, 8, 8, ORE);
        });
        withConfig(level, OBFUSCATE, () -> helper.assertTrue(
                send(helper, level, chunk[0]).getBlockState(8, 8, 8) == STONE, "buried ore was sent after a reload"));
        helper.succeed();
    }

    /** A packet that never becomes ready blocks everything queued behind it for that player. */
    @GameTest
    public void aFailedObfuscationStillReleasesThePacket(GameTestHelper helper) {
        if (skipped(helper)) return;
        ServerLevel level = helper.getLevel();
        withConfig(level, HIDE, () -> {
            LevelChunk chunk = stoneChunk(level, new ChunkPos(2040, 2000));
            var packet = packet(level, chunk);
            awaitReady(helper, packet);
            ((com.echubbuck.admintools.antixray.interfaces.IChunkPacket) (Object) packet).antixray$setReady(false);
            var controller = (ChunkPacketBlockControllerAntiXray) ((ILevel) level).getChunkPacketBlockController();
            var broken = new ChunkPacketInfoAntiXray(packet, chunk, controller);
            broken.setBits(0, 4);
            broken.setPresetValues(0, new BlockState[]{STONE});
            broken.run();
            helper.assertTrue(((IPacket) (Object) packet).isAntixray$ready(), "failed worker stalled queue");
            ((com.echubbuck.admintools.antixray.interfaces.IChunkPacket) (Object) packet).antixray$setReady(false);
            var rejected = new ChunkPacketInfoAntiXray(packet, chunk, controller);
            rejected.dispatch(task -> { throw new java.util.concurrent.RejectedExecutionException(); }, rejected);
            helper.assertTrue(((IPacket) (Object) packet).isAntixray$ready(), "a failed packet was never released");
        });
        helper.succeed();
    }

    @GameTest
    public void exactDimensionAndOwnerCommands(GameTestHelper helper) {
        var toml = new Toml().read("[overworld]\nupdateRadius = 1\n['example:overworld']\nupdateRadius = 4");
        helper.assertTrue(new WorldConfig(net.minecraft.resources.Identifier.parse("example:overworld"), toml).updateRadius == 4
                && new WorldConfig(net.minecraft.resources.Identifier.parse("other:overworld"), toml).updateRadius == 2,
                "vanilla alias masked custom dimension");
        var player = (ServerPlayer) helper.makeMockServerPlayer(GameType.SURVIVAL);
        var server = helper.getLevel().getServer();
        var players = server.getPlayerList();
        var id = new NameAndId(player.getGameProfile());
        var dispatcher = new com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack>();
        com.echubbuck.admintools.commands.AdminAccessCommand.register(dispatcher);
        com.echubbuck.admintools.commands.AdminToolsCommand.register(dispatcher);
        com.echubbuck.admintools.commands.InvSeeCommand.register(dispatcher);
        try {
            for (var level : List.of(LevelBasedPermissionSet.GAMEMASTER, LevelBasedPermissionSet.ADMIN,
                    LevelBasedPermissionSet.OWNER)) {
                players.op(id, Optional.of(level), Optional.empty());
                boolean owner = level == LevelBasedPermissionSet.OWNER;
                helper.assertTrue(com.echubbuck.admintools.identity.ItemDuplicateDetector.shouldNotify(player) == owner,
                        "wrong duplicate notification level");
                for (String node : List.of("adminaccess", "admintools", "invsee"))
                    helper.assertTrue(dispatcher.getRoot().getChild(node).canUse(player.createCommandSourceStack()) == owner,
                            "wrong command access for " + level);
            }
        } finally { players.deop(id); }
        AdminToolsMod.getPermissionManager().grant(player.getUUID(), "admintools.invsee");
        helper.assertTrue(dispatcher.getRoot().getChild("invsee").canUse(player.createCommandSourceStack())
                && !dispatcher.getRoot().getChild("adminaccess").canUse(player.createCommandSourceStack()),
                "viewer grant exceeded its scope");
        helper.succeed();
    }

    @GameTest
    public void onlyOwnersBypassAutomatically(GameTestHelper helper) {
        if (skipped(helper)) return;
        ServerLevel level = helper.getLevel();
        ServerPlayer player = (ServerPlayer) helper.makeMockServerPlayer(GameType.SURVIVAL);
        var players = level.getServer().getPlayerList();
        NameAndId id = new NameAndId(player.getGameProfile());
        withConfig(level, "usePermission = true\n" + HIDE, () -> {
            var controller = ((ILevel) level).getChunkPacketBlockController();
            try {
                players.op(id, Optional.of(LevelBasedPermissionSet.GAMEMASTER), Optional.empty());
                helper.assertTrue(controller.shouldModify(player), "OP level 2 bypassed anti-xray");
                players.op(id, Optional.of(LevelBasedPermissionSet.OWNER), Optional.empty());
                helper.assertTrue(!controller.shouldModify(player), "OP level 4 did not bypass anti-xray");
            } finally {
                players.deop(id);
            }
        });
        helper.succeed();
    }

    /** Runs with and without the engine: chunks must reach a joined player in complete, ordered batches. */
    @GameTest(maxTicks = 200)
    public void joinedPlayerReceivesOrderedChunkBatches(GameTestHelper helper) {
        // The test server runs unpaced. Prepare the mock login area in the
        // disposable level before measuring delivery, including the adjacent faces.
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) helper.getLevel().getChunk(x, z);
        }
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        Connection connection = field(ServerCommonPacketListenerImpl.class, player.connection, "connection");
        EmbeddedChannel channel = field(Connection.class, connection, "channel");
        List<Object> sent = new ArrayList<>();
        helper.onEachTick(() -> {
            // Give the real asynchronous chunk and lighting workers CPU time between polls.
            java.util.concurrent.locks.LockSupport.parkNanos(5_000_000L);
            connection.tick();
            channel.runPendingTasks();
            for (Object message; (message = channel.readOutbound()) != null; ) sent.add(message);
        });
        helper.succeedWhen(() -> {
            int chunks = 0;
            int batches = 0;
            boolean open = false;
            for (Object message : sent) {
                if (message instanceof ClientboundChunkBatchStartPacket) {
                    helper.assertTrue(!open, "a chunk batch started inside another");
                    open = true;
                    chunks = 0;
                } else if (message instanceof ClientboundLevelChunkWithLightPacket) {
                    helper.assertTrue(open, "a chunk arrived outside its batch");
                    chunks++;
                } else if (message instanceof ClientboundChunkBatchFinishedPacket finished) {
                    helper.assertTrue(open && finished.batchSize() == chunks && chunks > 0, "incomplete chunk batch");
                    open = false;
                    batches++;
                }
            }
            helper.assertTrue(batches > 0, "no complete chunk batch arrived; received " + sent.stream()
                    .map(message -> message.getClass().getSimpleName()).distinct().toList());
            player.level().getServer().getPlayerList().remove(player);
        });
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Class<?> owner, Object instance, String name) {
        try {
            var field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return (T) field.get(instance);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Object> controllers(MinecraftServer server) {
        List<Object> controllers = new ArrayList<>();
        server.getAllLevels().forEach(level -> controllers.add(((ILevel) level).getChunkPacketBlockController()));
        return controllers;
    }

    private static boolean skipped(GameTestHelper helper) {
        if (AntiXrayCompatibility.active()) return false;
        helper.succeed();
        return true;
    }

    private static String config(int mode) {
        return """
                [overworld]
                enabled = true
                engineMode = %d
                maxBlockHeight = 256
                hiddenBlocks = ["diamond_ore", "iron_ore", "gold_ore"]
                replacementBlocks = ["stone"]
                """.formatted(mode);
    }

    private static void withConfig(ServerLevel level, String toml, Runnable test) {
        Toml previous = Config.toml;
        try {
            Config.toml = new Toml().read(toml);
            ((ILevel) level).initValues();
            test.run();
        } finally {
            Config.toml = previous;
            ((ILevel) level).initValues();
        }
    }

    /** A detached chunk, solid stone in and around the tested section. */
    private static LevelChunk stoneChunk(ServerLevel level, ChunkPos pos) {
        LevelChunk chunk = new LevelChunk(level, pos);
        fill(chunk);
        return chunk;
    }

    private static void fill(LevelChunk chunk) {
        for (int offset = -1; offset <= 1; offset++) {
            LevelChunkSection section = chunk.getSection(chunk.getSectionIndexFromSectionY(SECTION_Y + offset));
            for (int i = 0; i < 4096; i++) section.setBlockState(i & 15, i >> 8, (i >> 4) & 15, STONE);
        }
    }

    private static LevelChunkSection section(LevelChunk chunk) {
        return chunk.getSection(chunk.getSectionIndexFromSectionY(SECTION_Y));
    }

    private static void set(LevelChunk chunk, int x, int y, int z, BlockState state) {
        section(chunk).setBlockState(x, y, z, state);
    }

    private static ClientboundLevelChunkWithLightPacket packet(ServerLevel level, LevelChunk chunk) {
        return new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null);
    }

    private static LevelChunkSection send(GameTestHelper helper, ServerLevel level, LevelChunk chunk) {
        var packet = packet(level, chunk);
        awaitReady(helper, packet);
        return decode(level, chunk, data(packet));
    }

    private static void awaitReady(GameTestHelper helper, ClientboundLevelChunkWithLightPacket packet) {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!((IPacket) (Object) packet).isAntixray$ready()) {
            helper.assertTrue(System.nanoTime() < deadline, "the chunk packet never became ready to send");
            Thread.onSpinWait();
        }
    }

    /** The accessor is getChunkData() in 26.2 and chunkData() in 26.3. */
    private static ClientboundLevelChunkPacketData data(ClientboundLevelChunkWithLightPacket packet) {
        var accessor = Arrays.stream(packet.getClass().getMethods())
                .filter(m -> m.getReturnType() == ClientboundLevelChunkPacketData.class && m.getParameterCount() == 0)
                .findFirst().orElseThrow();
        try {
            return (ClientboundLevelChunkPacketData) accessor.invoke(packet);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static LevelChunkSection decode(ServerLevel level, LevelChunk chunk, ClientboundLevelChunkPacketData data) {
        FriendlyByteBuf buffer = data.getReadBuffer();
        LevelChunkSection section = null;
        for (int i = 0; i <= chunk.getSectionIndexFromSectionY(SECTION_Y); i++) {
            section = new LevelChunkSection(level.palettedContainerFactory());
            section.read(buffer);
        }
        return section;
    }
}
