package dev.createnetworklogistics;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

final class StorageBusBlock extends ConnectedStorageBlock implements SimpleWaterloggedBlock {
    private static final VoxelShape HUB = box(4, 4, 4, 12, 12, 12);

    StorageBusBlock(DeviceType type, Properties properties) {
        super(type, properties);
        registerDefaultState(defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(BlockStateProperties.WATERLOGGED);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        boolean waterlogged = context.getLevel().getFluidState(context.getClickedPos()).getType() == Fluids.WATER;
        return super.getStateForPlacement(context).setValue(BlockStateProperties.WATERLOGGED, waterlogged);
    }

    @Override
    protected BlockState updateShape(BlockState state, Direction side, BlockState neighbour, LevelAccessor level,
            BlockPos pos, BlockPos neighbourPos) {
        if (state.getValue(BlockStateProperties.WATERLOGGED)) {
            level.scheduleTick(pos, Fluids.WATER, Fluids.WATER.getTickDelay(level));
        }
        return super.updateShape(state, side, neighbour, level, pos, neighbourPos);
    }

    @Override
    protected FluidState getFluidState(BlockState state) {
        return state.getValue(BlockStateProperties.WATERLOGGED) ? Fluids.WATER.getSource(false) : super.getFluidState(state);
    }

    @Override
    protected boolean canBeReplaced(BlockState state, Fluid fluid) {
        return false;
    }

    static double endpointRecess(BlockGetter level, BlockPos pos, Direction side) {
        BlockPos target = pos.relative(side);
        BlockState neighbour = level.getBlockState(target);
        if (!StorageConnections.canExposeStorage(neighbour)) {
            return 0;
        }
        Direction.Axis axis = side.getAxis();
        double recess = 1;
        for (var bounds : neighbour.getShape(level, target).toAabbs()) {
            if (axis != Direction.Axis.X && (bounds.minX >= 0.75 || bounds.maxX <= 0.25)
                    || axis != Direction.Axis.Y && (bounds.minY >= 0.75 || bounds.maxY <= 0.25)
                    || axis != Direction.Axis.Z && (bounds.minZ >= 0.75 || bounds.maxZ <= 0.25)) {
                continue;
            }
            double distance = side.getAxisDirection() == Direction.AxisDirection.POSITIVE
                    ? axis.choose(bounds.minX, bounds.minY, bounds.minZ)
                    : 1 - axis.choose(bounds.maxX, bounds.maxY, bounds.maxZ);
            recess = Math.min(recess, distance);
        }
        return recess < 1 ? Math.max(0, recess) : 0;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        VoxelShape shape = HUB;
        for (Direction side : Direction.values()) {
            if (state.getValue(StorageConnections.property(side))) {
                VoxelShape arm = switch (side) {
                    case DOWN -> box(4, 0, 4, 12, 4, 12);
                    case UP -> box(4, 12, 4, 12, 16, 12);
                    case NORTH -> box(4, 4, 0, 12, 12, 4);
                    case SOUTH -> box(4, 4, 12, 12, 12, 16);
                    case WEST -> box(0, 4, 4, 4, 12, 12);
                    case EAST -> box(12, 4, 4, 16, 12, 12);
                };
                shape = Shapes.or(shape, arm);
            }
        }
        return shape;
    }
}
