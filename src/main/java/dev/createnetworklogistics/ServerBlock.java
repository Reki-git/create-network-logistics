package dev.createnetworklogistics;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

final class ServerBlock extends MountedDeviceBlock {
    ServerBlock(DeviceType type, Properties properties) {
        super(type, properties);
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
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean moving) {
        super.onPlace(state, level, pos, oldState, moving);
        if (level instanceof ServerLevel serverLevel && oldState.is(this)
                && (state.getValue(BlockStateProperties.FACING) != oldState.getValue(BlockStateProperties.FACING)
                    || shaftFace(state) != shaftFace(oldState))) {
            NetworkWorld.get(serverLevel).invalidateStorage();
            serverLevel.invalidateCapabilities(pos);
            serverLevel.scheduleTick(pos, this, 1);
        }
    }

    @Override
    protected BlockState updateShape(BlockState state, Direction side, BlockState neighbour, LevelAccessor level,
            BlockPos pos, BlockPos neighbourPos) {
        return StorageConnections.update(super.updateShape(state, side, neighbour, level, pos, neighbourPos),
                side, neighbour, level, neighbourPos);
    }

    @Override
    protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        BlockState updated = StorageConnections.refresh(state, level, pos);
        if (state != updated) {
            level.setBlock(pos, updated, Block.UPDATE_CLIENTS);
        }
    }

}
