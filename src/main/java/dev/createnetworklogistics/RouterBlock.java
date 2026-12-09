package dev.createnetworklogistics;

import net.createmod.catnip.math.VoxelShaper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

final class RouterBlock extends MountedDeviceBlock {
    // The pixel circle and centered aerial are invariant under quarter turns.
    private static final VoxelShaper SHAPE = VoxelShaper.forDirectional(Shapes.or(
            box(5, 0, 0, 11, 8, 16),
            box(3, 0, 1, 13, 8, 15),
            box(2, 0, 2, 14, 8, 14),
            box(1, 0, 3, 15, 8, 13),
            box(0, 0, 5, 16, 8, 11),
            box(6, 8, 6, 10, 9, 10),
            box(7, 9, 7, 9, 14, 9)).optimize(), Direction.DOWN);

    RouterBlock(DeviceType type, Properties properties) {
        super(type, properties.noOcclusion());
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE.get(shaftFace(state));
    }
}
