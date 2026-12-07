package dev.luke;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Multi-chest store and restore on a real server level: real chest blocks placed in the world, the same
 * {@link VaultTargets.WorldAccess} the commands use, {@link VaultService} for the store and restore. Not covered
 * here: a live player or the commands, client sync, creative mode, LAN, or chunk loading and unloading.
 */
public class WorldvaultGameTests {
    static final int SINGLE_CHUNK = 27 * 2048 - 269;

    interface Body { void run() throws Exception; }

    /** Runs the body once on the first tick; any exception or failed assertion fails the test with its message. */
    static void check(GameTestHelper helper, Body body) {
        try {
            body.run();
        } catch (Throwable t) {
            helper.fail(t.getClass().getSimpleName() + ": " + t.getMessage());
            return;
        }
        helper.succeed();
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static byte[] data(int size, int seed) {
        byte[] b = new byte[size];
        new Random(seed).nextBytes(b);
        return b;
    }

    static VaultTargets.WorldAccess access(GameTestHelper helper) {
        return WorldvaultMod.access(helper.getLevel());
    }

    static BlockPos single(GameTestHelper helper, int x, int z) {
        helper.setBlock(new BlockPos(x, 1, z), Blocks.CHEST);
        return helper.absolutePos(new BlockPos(x, 1, z));
    }

    /** A double chest facing north with its left half at (x, 1, z); returns the left half's absolute position. */
    static BlockPos doubleChest(GameTestHelper helper, int x, int z) {
        BlockState left = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH).setValue(ChestBlock.TYPE, ChestType.LEFT);
        BlockPos leftRel = new BlockPos(x, 1, z);
        BlockPos rightRel = leftRel.relative(ChestBlock.getConnectedDirection(left));
        helper.setBlock(leftRel, left);
        helper.setBlock(rightRel, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH).setValue(ChestBlock.TYPE, ChestType.RIGHT));
        return helper.absolutePos(leftRel);
    }

    static int books(ServerLevel level, BlockPos pos) {
        ChestBlockEntity chest = (ChestBlockEntity) level.getBlockEntity(pos);
        int n = 0;
        for (int i = 0; i < chest.getContainerSize(); i++) if (!chest.getItem(i).isEmpty()) n++;
        return n;
    }

    static Path temp() throws IOException {
        return Files.createTempDirectory("worldvault-gametest");
    }

    static VaultService.ChestResolver resolver(VaultTargets.WorldAccess world) {
        return chunk -> VaultTargets.open(world, chunk);
    }

    @GameTest
    public void threeSingleChestsRoundTrip(GameTestHelper helper) {
        check(helper, () -> {
            VaultTargets.WorldAccess world = access(helper);
            List<BlockPos> chests = List.of(single(helper, 0, 0), single(helper, 2, 0), single(helper, 4, 0));
            byte[] original = data(2 * SINGLE_CHUNK + 1234, 1);
            Path root = temp();
            VaultIndexStore index = new VaultIndexStore(root);
            VaultIndexV2.Entry entry = VaultService.commit(VaultService.prepare("three.bin", original, VaultTargets.targets(world, chests), index));
            require(entry.chunks().size() == 3, "expected 3 chunks, got " + entry.chunks().size());
            for (BlockPos pos : chests) require(books(helper.getLevel(), pos) > 0, "chest at " + pos + " holds no books");
            WorldvaultCodec.File restored = VaultService.restoreTo(index.load().get(0), resolver(world), root.resolve("out"));
            require(java.util.Arrays.equals(original, restored.bytes()), "restored bytes differ");
            require(java.util.Arrays.equals(original, Files.readAllBytes(root.resolve("out/three.bin"))), "output file differs");
        });
    }

    @GameTest
    public void doubleChestsRoundTrip(GameTestHelper helper) {
        check(helper, () -> {
            VaultTargets.WorldAccess world = access(helper);
            List<BlockPos> chests = List.of(doubleChest(helper, 0, 0), doubleChest(helper, 0, 3));
            byte[] original = data(54 * 2048 - 269 + 5000, 2); // spills into a second double chest
            Path root = temp();
            VaultIndexStore index = new VaultIndexStore(root);
            VaultIndexV2.Entry entry = VaultService.commit(VaultService.prepare("double.bin", original, VaultTargets.targets(world, chests), index));
            require(entry.chunks().size() == 2, "expected 2 chunks, got " + entry.chunks().size());
            require(entry.chunks().stream().allMatch(VaultIndexV2.Chunk::doubleChest), "chunks not recorded as double chests");
            require(books(helper.getLevel(), chests.get(0)) == 27, "first double chest's left half should be full");
            WorldvaultCodec.File restored = VaultService.restoreTo(index.load().get(0), resolver(world), root.resolve("out"));
            require(java.util.Arrays.equals(original, restored.bytes()), "restored bytes differ");
        });
    }

    @GameTest
    public void mixedSinglesAndDoubleRoundTrip(GameTestHelper helper) {
        check(helper, () -> {
            VaultTargets.WorldAccess world = access(helper);
            List<BlockPos> chests = List.of(single(helper, 0, 0), doubleChest(helper, 0, 3), single(helper, 4, 0));
            byte[] original = data(2 * SINGLE_CHUNK + 77, 3);
            Path root = temp();
            VaultIndexStore index = new VaultIndexStore(root);
            VaultIndexV2.Entry entry = VaultService.commit(VaultService.prepare("mixed.bin", original, VaultTargets.targets(world, chests), index));
            require(entry.chunks().size() == 3, "expected 3 chunks, got " + entry.chunks().size());
            require(!entry.chunks().get(0).doubleChest() && entry.chunks().get(1).doubleChest(), "double flag not recorded per chest");
            WorldvaultCodec.File restored = VaultService.restoreTo(index.load().get(0), resolver(world), root.resolve("out"));
            require(java.util.Arrays.equals(original, restored.bytes()), "restored bytes differ");
        });
    }

    @GameTest
    public void scanRangeListsADoubleChestOnce(GameTestHelper helper) {
        check(helper, () -> {
            VaultTargets.WorldAccess world = access(helper);
            single(helper, 0, 0);
            doubleChest(helper, 2, 0);
            single(helper, 5, 0);
            List<BlockPos> found = VaultTargets.scanRange(world, helper.absolutePos(new BlockPos(0, 1, 0)), helper.absolutePos(new BlockPos(7, 1, 0)));
            require(found.size() == 3, "expected 3 chests (one double listed once), got " + found.size());
        });
    }

    @GameTest
    public void occupiedChestIsRefusedAndNothingIsWritten(GameTestHelper helper) {
        check(helper, () -> {
            VaultTargets.WorldAccess world = access(helper);
            List<BlockPos> chests = List.of(single(helper, 0, 0), single(helper, 2, 0));
            ((ChestBlockEntity) helper.getLevel().getBlockEntity(chests.get(1))).setItem(3, new ItemStack(Items.DIAMOND, 2));
            Path root = temp();
            VaultIndexStore index = new VaultIndexStore(root);
            try {
                VaultService.prepare("full.bin", data(SINGLE_CHUNK + 10, 4), VaultTargets.targets(world, chests), index);
                throw new AssertionError("prepare accepted an occupied chest");
            } catch (IllegalArgumentException expected) {
                // refused
            }
            require(books(helper.getLevel(), chests.get(0)) == 0, "first chest was written to");
            require(helper.getLevel().getBlockEntity(chests.get(1)) instanceof ChestBlockEntity c && c.getItem(3).getCount() == 2, "diamonds were disturbed");
            require(index.load().isEmpty(), "an index row was written");
        });
    }

    @GameTest
    public void chestOutsideLoadedChunksIsRefused(GameTestHelper helper) {
        check(helper, () -> {
            VaultTargets.WorldAccess world = access(helper);
            BlockPos far = new BlockPos(5_000_000, 64, 5_000_000);
            require(!world.isLoaded(far), "test position is unexpectedly loaded");
            try {
                VaultTargets.targets(world, List.of(far));
                throw new AssertionError("an unloaded chest was accepted");
            } catch (IllegalArgumentException expected) {
                require(expected.getMessage().contains("not loaded"), "unexpected message: " + expected.getMessage());
            }
            require(!world.isLoaded(far), "the check loaded the chunk");
        });
    }

    @GameTest
    public void restoreFailsCleanlyWhenAChestIsBroken(GameTestHelper helper) {
        check(helper, () -> {
            VaultTargets.WorldAccess world = access(helper);
            List<BlockPos> chests = List.of(single(helper, 0, 0), single(helper, 2, 0));
            Path root = temp();
            VaultIndexStore index = new VaultIndexStore(root);
            VaultService.commit(VaultService.prepare("gone.bin", data(SINGLE_CHUNK + 500, 5), VaultTargets.targets(world, chests), index));
            helper.setBlock(new BlockPos(2, 1, 0), Blocks.AIR);
            try {
                VaultService.restoreTo(index.load().get(0), resolver(world), root.resolve("out"));
                throw new AssertionError("restore succeeded with a chest missing");
            } catch (VaultService.ChestMissingException expected) {
                // reported
            }
            require(!Files.exists(root.resolve("out/gone.bin")), "a partial output file was left");
        });
    }

    @GameTest
    public void restoreFailsWhenABookWasTakenOut(GameTestHelper helper) {
        check(helper, () -> {
            VaultTargets.WorldAccess world = access(helper);
            List<BlockPos> chests = List.of(single(helper, 0, 0), single(helper, 2, 0));
            Path root = temp();
            VaultIndexStore index = new VaultIndexStore(root);
            VaultService.commit(VaultService.prepare("short.bin", data(SINGLE_CHUNK + 500, 6), VaultTargets.targets(world, chests), index));
            ((ChestBlockEntity) helper.getLevel().getBlockEntity(chests.get(0))).setItem(0, ItemStack.EMPTY);
            try {
                VaultService.restoreTo(index.load().get(0), resolver(world), root.resolve("out"));
                throw new AssertionError("restore succeeded with a book missing");
            } catch (IOException expected) {
                // reported
            }
            require(!Files.exists(root.resolve("out/short.bin")), "a partial output file was left");
        });
    }
}
