package dev.createnetworklogistics;

import com.simibubi.create.foundation.block.WrenchableDirectionalBlock;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;

final class StorageDriveBlock extends WrenchableDirectionalBlock implements EntityBlock {
    static final BooleanProperty CONNECTED = BooleanProperty.create("connected");
    static final BooleanProperty CEILING = BooleanProperty.create("ceiling");

    StorageDriveBlock(Properties properties) {
        super(properties);
        registerDefaultState(defaultBlockState().setValue(FACING, Direction.NORTH)
                .setValue(CEILING, false).setValue(CONNECTED, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(CONNECTED, CEILING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Direction face = context.getClickedFace();
        Direction front = face.getAxis().isHorizontal() ? face : context.getHorizontalDirection().getOpposite();
        return defaultBlockState().setValue(FACING, front).setValue(CEILING, face == Direction.DOWN);
    }

    @Override
    public BlockState getRotatedBlockState(BlockState state, Direction clickedFace) {
        if (clickedFace.getAxis() == Direction.Axis.Y) {
            return state.setValue(FACING, state.getValue(FACING).getClockWise());
        }
        return state;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new StorageDrive(pos, state);
    }

    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        return level.isClientSide || type != NetworkContent.DRIVE_ENTITY.get() ? null
                : (world, pos, current, entity) -> StorageDrive.tick((ServerLevel) world, (StorageDrive) entity);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player instanceof ServerPlayer && level.getBlockEntity(pos) instanceof StorageDrive drive) {
            player.openMenu(new SimpleMenuProvider((id, inventory, owner) -> new StorageDriveMenu(id, inventory, drive),
                    getName()), buffer -> buffer.writeBlockPos(drive.getBlockPos()));
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        if (level instanceof ServerLevel server && level.getBlockEntity(pos) instanceof StorageDrive drive) {
            var data = NodeAccess.itemData(stack);
            if (data.contains(StorageDrive.DATA, Tag.TAG_COMPOUND)) {
                drive.readContents(data.getCompound(StorageDrive.DATA), server.registryAccess());
                drive.setChanged();
            }
            NetworkWorld.get(server).invalidateStorage();
        }
    }

    @Override
    public boolean onDestroyedByPlayer(BlockState state, Level level, BlockPos pos, Player player,
                                       boolean willHarvest, FluidState fluid) {
        var contents = creativeContents(state, level, pos, player);
        boolean removed = super.onDestroyedByPlayer(state, level, pos, player, willHarvest, fluid);
        if (removed) {
            contents.forEach(stack -> popResource(level, pos, stack));
        }
        return removed;
    }

    @Override
    public InteractionResult onSneakWrenched(BlockState state, UseOnContext context) {
        var level = context.getLevel();
        var pos = context.getClickedPos();
        var contents = creativeContents(state, level, pos, context.getPlayer());
        InteractionResult result = super.onSneakWrenched(state, context);
        if (!level.getBlockState(pos).is(this)) {
            contents.forEach(stack -> popResource(level, pos, stack));
        }
        return result;
    }

    private static List<ItemStack> creativeContents(BlockState state, Level level, BlockPos pos, Player player) {
        if (player != null && player.isCreative() && level instanceof ServerLevel server
                && level.getBlockEntity(pos) instanceof StorageDrive drive && drive.bound()) {
            return getDrops(state, server, pos, drive);
        }
        return List.of();
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moving) {
        if (!state.is(replacement.getBlock()) && level instanceof ServerLevel server) {
            NetworkWorld.get(server).invalidateStorage();
        }
        super.onRemove(state, level, pos, replacement, moving);
    }
}
