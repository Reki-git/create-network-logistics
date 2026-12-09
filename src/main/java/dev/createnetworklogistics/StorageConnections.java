package dev.createnetworklogistics;

import com.simibubi.create.content.logistics.packager.PackagerBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.neoforged.neoforge.capabilities.Capabilities;

final class StorageConnections {
    private StorageConnections() {}

    static BooleanProperty property(Direction side) {
        return switch (side) {
            case DOWN -> BlockStateProperties.DOWN;
            case UP -> BlockStateProperties.UP;
            case NORTH -> BlockStateProperties.NORTH;
            case SOUTH -> BlockStateProperties.SOUTH;
            case WEST -> BlockStateProperties.WEST;
            case EAST -> BlockStateProperties.EAST;
        };
    }

    static boolean serverFace(BlockState server, Direction side) {
        return server.getBlock() instanceof ServerBlock block && side != block.shaftFace(server)
                && side != server.getValue(BlockStateProperties.FACING);
    }

    static boolean connector(BlockState state) {
        return state.getBlock() instanceof ConnectedStorageBlock;
    }

    static boolean rejectsBus(BlockState state) {
        return state.getBlock() instanceof RouterBlock
                || state.getBlock() instanceof DeskDeviceBlock device && device.type.family == DeviceType.Family.TICKER
                || state.getBlock() instanceof PackagerBlock || FluidLogisticsSupport.isPackager(state);
    }

    static boolean interfaceFace(BlockState port, Direction side) {
        return port.getBlock() instanceof DeviceBlock device
                && device.type.family == DeviceType.Family.ACCESS
                && port.getValue(BlockStateProperties.FACING) != side;
    }

    static BlockState update(BlockState state, Direction side, BlockState neighbour, BlockGetter level, BlockPos neighbourPos) {
        BooleanProperty connection = property(side);
        if (!state.hasProperty(connection)) {
            return state;
        }
        if (state.getBlock() instanceof AccessInterfaceBlock) {
            return state.setValue(connection, connector(neighbour));
        }
        Direction opposite = side.getOpposite();
        if (state.getBlock() instanceof ServerBlock) {
            return state.setValue(connection, serverFace(state, side)
                    && (neighbour.getBlock() instanceof StorageBusBlock || neighbour.getBlock() instanceof StorageDriveBlock));
        }
        if (state.getBlock() instanceof StorageBusBlock && rejectsBus(neighbour)) {
            return state.setValue(connection, false);
        }
        boolean connected = connector(neighbour)
                || serverFace(neighbour, opposite) || interfaceFace(neighbour, opposite);
        if (!connected && canExposeStorage(neighbour)) {
            connected = level instanceof ServerLevel serverLevel
                    ? hasInventory(serverLevel, neighbourPos, opposite) : state.getValue(connection);
        }
        return state.setValue(connection, connected);
    }

    static boolean canExposeStorage(BlockState state) {
        return !state.isAir() && !(state.getBlock() instanceof DeviceBlock) && !(state.getBlock() instanceof PoweredDeviceBlock);
    }

    static boolean hasInventory(ServerLevel level, BlockPos pos, Direction side) {
        return level.hasChunkAt(pos) && canExposeStorage(level.getBlockState(pos))
                && (level.getBlockState(pos).getBlock() instanceof StorageDriveBlock
                || level.getCapability(Capabilities.ItemHandler.BLOCK, pos, side) != null
                || level.getCapability(Capabilities.FluidHandler.BLOCK, pos, side) != null);
    }

    static BlockState refresh(BlockState state, BlockGetter level, BlockPos pos) {
        for (Direction side : Direction.values()) {
            BlockPos neighbour = pos.relative(side);
            if (level instanceof ServerLevel serverLevel && !serverLevel.hasChunkAt(neighbour)) {
                continue;
            }
            state = update(state, side, level.getBlockState(neighbour), level, neighbour);
        }
        return state;
    }

    static BlockState disconnected(BlockState state) {
        for (Direction side : Direction.values()) {
            BooleanProperty connection = property(side);
            if (state.hasProperty(connection)) {
                state = state.setValue(connection, false);
            }
        }
        return state;
    }

    static BlockState rotate(BlockState state, Rotation rotation) {
        return remap(state, rotation::rotate);
    }

    static BlockState mirror(BlockState state, Mirror mirror) {
        return remap(state, mirror::mirror);
    }

    static BlockState remap(BlockState state, java.util.function.UnaryOperator<Direction> transform) {
        var facing = state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                ? BlockStateProperties.HORIZONTAL_FACING : BlockStateProperties.FACING;
        BlockState result = state.setValue(facing, transform.apply(state.getValue(facing)));
        if (state.hasProperty(MountedDeviceBlock.SHAFT_FACE)) {
            result = result.setValue(MountedDeviceBlock.SHAFT_FACE, transform.apply(state.getValue(MountedDeviceBlock.SHAFT_FACE)));
        }
        for (Direction side : Direction.values()) {
            BooleanProperty from = property(side);
            if (state.hasProperty(from)) {
                result = result.setValue(property(transform.apply(side)), state.getValue(from));
            }
        }
        return result;
    }
}
