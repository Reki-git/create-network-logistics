package dev.createnetworklogistics;

import com.simibubi.create.content.equipment.wrench.WrenchItem;
import com.simibubi.create.foundation.block.WrenchableDirectionalBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;

class DeviceBlock extends WrenchableDirectionalBlock implements EntityBlock {
    final DeviceType type;

    DeviceBlock(DeviceType type, Properties properties) {
        super(properties);
        this.type = type;
        Direction back = type.family == DeviceType.Family.TERMINAL || type.family == DeviceType.Family.TICKER
                ? Direction.DOWN : Direction.NORTH;
        registerDefaultState(stateDefinition.any().setValue(FACING, back));
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(BlockStateProperties.FACING, context.getClickedFace().getOpposite());
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new PassiveNode(pos, state);
    }

    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (type != NetworkContent.PASSIVE.get() || this.type.family == DeviceType.Family.BUS
                || level.isClientSide && this.type.family != DeviceType.Family.ACCESS) {
            return null;
        }
        return (world, pos, blockState, entity) -> ((PassiveNode) entity).tick();
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
            Player player, InteractionHand hand, BlockHitResult hit) {
        return stack.getItem() instanceof WrenchItem ? ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION
                : super.useItemOn(stack, state, level, pos, player, hand, hit);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (type.family == DeviceType.Family.BUS || type.family == DeviceType.Family.ACCESS) {
            return InteractionResult.PASS;
        }
        if (type.family == DeviceType.Family.TERMINAL && hit.getDirection() != state.getValue(FACING).getOpposite()) {
            return InteractionResult.PASS;
        }
        return NodeAccess.open(level, pos, player);
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean moving) {
        super.onPlace(state, level, pos, oldState, moving);
        if (level instanceof ServerLevel serverLevel && oldState.is(this)
                && type.family == DeviceType.Family.ACCESS
                && state.getValue(FACING) != oldState.getValue(FACING)) {
            NetworkWorld.get(serverLevel).invalidateStorage();
            level.invalidateCapabilities(pos);
        }
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        NodeAccess.placed(level, pos, placer, stack);
    }

    @Override
    protected void neighborChanged(BlockState state, Level level, BlockPos pos, Block neighbor, BlockPos neighborPos, boolean moved) {
        if (level instanceof ServerLevel && type.family == DeviceType.Family.TICKER) {
            level.invalidateCapabilities(pos);
        }
        if (level instanceof ServerLevel serverLevel && (type.family == DeviceType.Family.BUS || type.family == DeviceType.Family.ACCESS)) {
            NetworkWorld.get(serverLevel).invalidateStorage();
            level.invalidateCapabilities(pos);
        }
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moving) {
        if (!state.is(replacement.getBlock())) {
            NodeAccess.removed(level, pos, moving);
            if (!moving && !level.isClientSide && level.getBlockEntity(pos) instanceof PassiveNode node) {
                node.destroy();
            }
        }
        super.onRemove(state, level, pos, replacement, moving);
    }
}
