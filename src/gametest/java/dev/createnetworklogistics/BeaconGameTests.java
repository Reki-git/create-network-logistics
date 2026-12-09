package dev.createnetworklogistics;

import com.simibubi.create.AllBlocks;
import com.simibubi.create.content.kinetics.motor.CreativeMotorBlockEntity;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.fml.ModList;

@GameTestHolder(CreateNetworkLogistics.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BeaconGameTests {
    @GameTest(template = "test_area")
    public static void groundRoutingSkipsAircraftUntilNeeded(GameTestHelper test) throws Throwable {
        if (!ModList.get().isLoaded("sable")) {
            test.succeed();
            return;
        }
        ServerLevel level = test.getLevel();
        var containerType = Class.forName("dev.ryanhcode.sable.api.sublevel.SubLevelContainer");
        var poseType = Class.forName("dev.ryanhcode.sable.companion.math.Pose3d");
        var subLevelType = Class.forName("dev.ryanhcode.sable.sublevel.SubLevel");
        var reasonType = Class.forName("dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason");
        var serverContainerType = Class.forName("dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer");
        Object container = MethodHandles.publicLookup().findStatic(containerType, "getContainer",
                MethodType.methodType(serverContainerType, ServerLevel.class)).invoke(level);
        var lookup = MethodHandles.publicLookup();
        Object aircraft = lookup.findVirtual(containerType, "allocateNewSubLevel", MethodType.methodType(subLevelType, poseType))
                .invoke(container, poseType.getConstructor().newInstance());
        try {
            var plotType = Class.forName("dev.ryanhcode.sable.sublevel.plot.LevelPlot");
            Object plot = lookup.findVirtual(subLevelType, "getPlot", MethodType.methodType(plotType)).invoke(aircraft);
            BlockPos plotCenter = (BlockPos) lookup.findVirtual(plotType, "getCenterBlock", MethodType.methodType(BlockPos.class)).invoke(plot);
            BlockPos origin = test.absolutePos(new BlockPos(2, 2, 4));
            var movingBeacon = new TestNode(level, plotCenter, DeviceType.DIMENSIONAL_BEACON, Vec3.atCenterOf(origin.east(2)));
            var groundBeacon = new TestNode(level, origin.east(2), DeviceType.DIMENSIONAL_BEACON, null);
            var west = new TestNode(level, origin, DeviceType.DIMENSIONAL_BEACON, null);
            var east = new TestNode(level, origin.east(4), DeviceType.DIMENSIONAL_BEACON, null);
            var source = new TestNode(level, origin.north(), DeviceType.ANDESITE_ROUTER, null);
            var target = new TestNode(level, origin.east(4).north(), DeviceType.ANDESITE_ROUTER, null);
            source.settings().router = west.id();
            target.settings().router = east.id();
            var world = new NetworkWorld();
            List.of(movingBeacon, groundBeacon, west, east, source, target).forEach(world::track);
            var firstRouter = world.node(source.id());
            var lastRouter = world.node(target.id());
            test.assertTrue(world.moving(movingBeacon) && movingBeacon.projections == 0,
                    "Registering a node in a Sable plot should identify it without projecting its position");
            var endpoints = List.of(firstRouter.id(), lastRouter.id());
            test.assertTrue(Routes.path(world, firstRouter, lastRouter, null).stream().map(NetworkNode::id).toList().equals(endpoints)
                            && movingBeacon.projections == 0,
                    "A complete ground path should prevent aircraft position sampling");
            world.remove(groundBeacon, true);
            test.assertTrue(Routes.path(world, firstRouter, lastRouter, null).stream().map(NetworkNode::id).toList().equals(endpoints)
                            && movingBeacon.projections == 1,
                    "A missing ground bridge should use the aircraft and sample its position only once in the tick");
        } finally {
            lookup.findVirtual(containerType, "removeSubLevel", MethodType.methodType(void.class, subLevelType, reasonType))
                    .invoke(container, aircraft, reasonType.getField("REMOVED").get(null));
        }
        test.succeed();
    }

    private static final class TestNode implements NetworkNode {
        private final PoweredNode entity;
        private final Vec3 projected;
        private int projections;

        TestNode(ServerLevel level, BlockPos pos, DeviceType type, Vec3 projected) {
            entity = new PoweredNode(pos, NetworkContent.block(type).defaultBlockState());
            entity.setLevel(level);
            this.projected = projected;
        }

        @Override public BlockEntity entity() { return entity; }
        @Override public DeviceType type() { return entity.type(); }
        @Override public Settings settings() { return entity.settings(); }
        @Override public boolean active() { return true; }

        @Override public Vec3 location() {
            projections++;
            return projected == null ? NetworkNode.super.location() : projected;
        }
    }

    @GameTest(template = "test_area")
    public static void oddCoverageUsesAllThreeAxes(GameTestHelper test) {
        Vec3 center = new Vec3(200.5, 70.5, -200.5);
        for (DeviceType type : DeviceType.values()) {
            if ((type.family != DeviceType.Family.BEACON && type.family != DeviceType.Family.ROUTER)
                    || Double.isInfinite(type.range)) {
                continue;
            }
            int side = (int) type.range;
            int edge = side / 2;
            test.assertTrue(type == DeviceType.DIMENSIONAL_BEACON ? side == 5 : Integer.bitCount(side + 1) == 1,
                    type + " should have the expected odd side length");
            test.assertTrue(Routes.within(type, center, center.add(edge, -edge, edge)), type + " should include its corner");
            test.assertTrue(!Routes.within(type, center, center.add(edge + 1, 0, 0))
                            && !Routes.within(type, center, center.add(0, -edge - 1, 0))
                            && !Routes.within(type, center, center.add(0, 0, edge + 1)),
                    type + " should exclude the first block outside every axis");
        }
        test.succeed();
    }

    @GameTest(template = "test_area")
    public static void beamPreferenceIsSavedAndSynced(GameTestHelper test) {
        var pos = new BlockPos(4, 2, 4);
        test.setBlock(pos, NetworkContent.block(DeviceType.ANDESITE_MECHANICAL_BEACON));
        PoweredNode beacon = test.getBlockEntity(pos);
        var registry = test.getLevel().registryAccess();
        test.assertTrue(!beacon.beamHidden(), "Existing or newly placed beacons should show their beam by default");
        beacon.toggleBeam();
        var saved = new CompoundTag();
        var update = new CompoundTag();
        beacon.write(saved, registry, false);
        beacon.write(update, registry, true);
        test.assertTrue(saved.getBoolean("BeaconBeamHidden") && update.getBoolean("BeaconBeamHidden"),
                "The hidden beam preference should be saved and sent to clients");
        beacon.toggleBeam();
        test.assertTrue(!beacon.beamHidden(), "A second click should restore the beam");
        beacon.read(saved, registry, false);
        test.assertTrue(beacon.beamHidden(), "Loading the saved data should restore the hidden beam");
        test.succeed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void bottomPowerControlsBeacon(GameTestHelper test) {
        var pos = new BlockPos(4, 2, 4);
        test.setBlock(pos, NetworkContent.block(DeviceType.DIMENSIONAL_BEACON));
        test.setBlock(pos.below(), AllBlocks.CREATIVE_MOTOR.getDefaultState()
                .setValue(BlockStateProperties.FACING, Direction.UP));
        CreativeMotorBlockEntity motor = test.getBlockEntity(pos.below());
        motor.generatedSpeed.setValue(128);
        test.startSequence()
                .thenIdle(5)
                .thenExecute(() -> test.assertTrue(!test.getBlockState(pos).getValue(PoweredDeviceBlock.ACTIVE),
                        "A Dimension Beacon should stay off at 128 RPM"))
                .thenExecute(() -> motor.generatedSpeed.setValue(256))
                .thenWaitUntil(() -> test.assertTrue(test.getBlockState(pos).getValue(PoweredDeviceBlock.ACTIVE),
                        "A Dimension Beacon should activate at 256 RPM"))
                .thenExecute(() -> test.setBlock(pos.below(), Blocks.AIR))
                .thenWaitUntil(() -> test.assertTrue(!test.getBlockState(pos).getValue(PoweredDeviceBlock.ACTIVE),
                        "Beacon should deactivate without bottom power"))
                .thenSucceed();
    }

    @GameTest(template = "test_area")
    public static void beaconMovesUntilClosed(GameTestHelper test) {
        var motion = new BeaconMotion();
        for (int i = 0; i < 14; i++) motion.tick(true);
        test.assertTrue(motion.opening(0) < 1 && motion.opening(1) == 1, "Opening should take 14 ticks");
        float angle = motion.rotation(1);
        for (int i = 0; i < 32; i++) motion.tick(true);
        test.assertTrue(Math.abs(motion.rotation(1) - angle - 48) < 0.001f
                        && BeaconMotion.height(1, 16, 0) > BeaconMotion.height(1, 48, 0),
                "Rotation and vertical movement must continue while open");
        motion.tick(false);
        float halfway = motion.opening(1);
        motion.tick(true);
        test.assertTrue(motion.opening(0) == halfway, "Reversing must preserve continuity");
        float beforeClose = motion.rotation(1);
        for (int i = 0; i < 20; i++) {
            motion.tick(false);
            test.assertTrue(motion.rotation(1) >= motion.rotation(0), "Closing must not reverse rotation");
        }
        float resting = motion.rotation(1);
        test.assertTrue(resting > beforeClose && resting < 90, "Closing must not snap to an axis");
        test.assertTrue(motion.opening(0) > 0 && motion.opening(1) == 0, "Closing should still take 20 ticks");
        motion.tick(false);
        test.assertTrue(motion.opening(0) == 0 && motion.rotation(1) == motion.rotation(0)
                && BeaconMotion.height(0, 16, 0) == 8, "The closed block must rest on the base");
        motion.tick(true);
        test.assertTrue(motion.rotation(0) == resting, "Reopening should start from the resting angle");
        test.succeed();
    }
}
