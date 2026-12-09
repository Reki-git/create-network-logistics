package dev.createnetworklogistics;

import net.createmod.catnip.math.VoxelShaper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

final class DeskDeviceBlock extends DeviceBlock {
    // FACING is the back. Viewed from the north, the tower is to the right of the monitor.
    private static final VoxelShaper COMPUTER = VoxelShaper.forDirectional(Shapes.or(
            box(5, 4, 8, 16, 13, 11),       // monitor
            box(6, 5, 11, 15, 12, 13),      // monitor back
            box(9, 1, 9, 12, 4, 12),        // stand
            box(7, 0, 8, 14, 1, 13),        // foot
            box(0, 0, 7, 4, 10, 14),        // tower
            box(4, 0, 1, 16, 1.5, 6)        // keyboard
    ).optimize(), Direction.SOUTH);
    private static final VoxelShaper TICKER = VoxelShaper.forDirectional(box(0, 0, 0, 16, 8, 16), Direction.DOWN);

    DeskDeviceBlock(DeviceType type, Properties properties) {
        super(type, properties.noOcclusion());
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        if (type.family == DeviceType.Family.TERMINAL) {
            return defaultBlockState().setValue(FACING, context.getHorizontalDirection());
        }
        // The ticker's FACING points from the model's bottom toward its support.
        return super.getStateForPlacement(context);
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        var shapes = type.family == DeviceType.Family.TERMINAL ? COMPUTER : TICKER;
        return shapes.get(state.getValue(FACING));
    }
}
