package dev.createnetworklogistics;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

abstract class ConnectedStorageBlock extends DeviceBlock {
    ConnectedStorageBlock(DeviceType type, Properties properties) {
        super(type, type.family == DeviceType.Family.BUS ? properties.noOcclusion() : properties);
        registerDefaultState(StorageConnections.disconnected(defaultBlockState()));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        for (Direction side : Direction.values()) {
            builder.add(StorageConnections.property(side));
        }
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return StorageConnections.refresh(super.getStateForPlacement(context), context.getLevel(), context.getClickedPos());
    }

    @Override
    protected BlockState updateShape(BlockState state, Direction side, BlockState neighbour, LevelAccessor level,
            BlockPos pos, BlockPos neighbourPos) {
        return StorageConnections.update(state, side, neighbour, level, neighbourPos);
    }

    @Override
    protected void neighborChanged(BlockState state, Level level, BlockPos pos, Block neighbor, BlockPos neighborPos, boolean moved) {
        super.neighborChanged(state, level, pos, neighbor, neighborPos, moved);
        if (level instanceof ServerLevel) {
            level.scheduleTick(pos, this, 1);
        }
    }

    @Override
    protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        BlockState updated = StorageConnections.refresh(state, level, pos);
        if (state != updated) {
            level.setBlock(pos, updated, Block.UPDATE_CLIENTS);
        }
    }

    @Override
    public BlockState rotate(BlockState state, Rotation rotation) {
        return StorageConnections.rotate(state, rotation);
    }

    @Override
    public BlockState mirror(BlockState state, Mirror mirror) {
        return StorageConnections.mirror(state, mirror);
    }
}
