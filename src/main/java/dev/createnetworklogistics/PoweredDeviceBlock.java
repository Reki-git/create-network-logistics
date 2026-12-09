package dev.createnetworklogistics;

import com.simibubi.create.content.equipment.wrench.WrenchItem;
import com.simibubi.create.content.kinetics.base.KineticBlock;
import com.simibubi.create.foundation.block.IBE;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;

class PoweredDeviceBlock extends KineticBlock implements IBE<PoweredNode> {
    static final BooleanProperty ACTIVE = BooleanProperty.create("active");
    final DeviceType type;

    PoweredDeviceBlock(DeviceType type, Properties properties) {
        super(properties);
        this.type = type;
        registerDefaultState(stateDefinition.any().setValue(ACTIVE, false)
                .setValue(frontProperty(), Direction.NORTH));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(ACTIVE, frontProperty());
    }

    DirectionProperty frontProperty() {
        return BlockStateProperties.HORIZONTAL_FACING;
    }

    Direction shaftFace(BlockState state) {
        return Direction.DOWN;
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Direction playerDirection = context.getHorizontalDirection();
        return defaultBlockState().setValue(frontProperty(),
                context.isSecondaryUseActive() ? playerDirection : playerDirection.getOpposite());
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return StorageConnections.rotate(state, rotation);
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return StorageConnections.mirror(state, mirror);
    }

    @Override
    public Direction.Axis getRotationAxis(BlockState state) {
        return shaftFace(state).getAxis();
    }

    @Override
    public boolean hasShaftTowards(LevelReader level, BlockPos pos, BlockState state, Direction direction) {
        return direction == shaftFace(state);
    }

    @Override
    protected boolean areStatesKineticallyEquivalent(BlockState first, BlockState second) {
        return first.is(second.getBlock()) && shaftFace(first) == shaftFace(second);
    }

    @Override
    public Class<PoweredNode> getBlockEntityClass() {
        return PoweredNode.class;
    }

    @Override
    public BlockEntityType<? extends PoweredNode> getBlockEntityType() {
        return NetworkContent.POWERED.get();
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
            Player player, InteractionHand hand, BlockHitResult hit) {
        return stack.getItem() instanceof WrenchItem ? ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION
                : super.useItemOn(stack, state, level, pos, player, hand, hit);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (type.family == DeviceType.Family.SERVER
                && hit.getDirection() != state.getValue(frontProperty())) {
            return InteractionResult.PASS;
        }
        return NodeAccess.open(level, pos, player);
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        NodeAccess.placed(level, pos, placer, stack);
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moving) {
        if (!state.is(replacement.getBlock())) {
            NodeAccess.removed(level, pos, moving);
        }
        super.onRemove(state, level, pos, replacement, moving);
        IBE.onRemove(state, level, pos, replacement);
    }
}
