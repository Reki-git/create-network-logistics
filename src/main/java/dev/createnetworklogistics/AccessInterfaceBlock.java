package dev.createnetworklogistics;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;

final class AccessInterfaceBlock extends ConnectedStorageBlock {
    static final BooleanProperty SERVER_CONNECTED = BooleanProperty.create("server_connected");
    static final BooleanProperty CONTAINER_CONNECTED = BooleanProperty.create("container_connected");

    AccessInterfaceBlock(DeviceType type, Properties properties) {
        super(type, properties);
        registerDefaultState(defaultBlockState().setValue(SERVER_CONNECTED, false).setValue(CONTAINER_CONNECTED, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(SERVER_CONNECTED, CONTAINER_CONNECTED);
    }

    @Override
    protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        BlockState updated = NetworkWorld.get(level).storage.interfaceLights(level, pos,
                StorageConnections.refresh(state, level, pos));
        if (state != updated) {
            level.setBlock(pos, updated, Block.UPDATE_CLIENTS);
        }
        level.scheduleTick(pos, this, 20);
    }

}
