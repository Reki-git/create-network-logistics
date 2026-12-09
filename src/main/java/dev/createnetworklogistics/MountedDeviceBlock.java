package dev.createnetworklogistics;

import com.simibubi.create.api.contraption.transformable.TransformableBlock;
import com.simibubi.create.content.contraptions.StructureTransform;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;

abstract class MountedDeviceBlock extends PoweredDeviceBlock implements TransformableBlock {
    static final DirectionProperty SHAFT_FACE = DirectionProperty.create("shaft_face");

    MountedDeviceBlock(DeviceType type, Properties properties) {
        super(type, properties);
        registerDefaultState(defaultBlockState().setValue(SHAFT_FACE, Direction.DOWN));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(SHAFT_FACE);
    }

    @Override
    DirectionProperty frontProperty() {
        return BlockStateProperties.FACING;
    }

    @Override
    Direction shaftFace(BlockState state) {
        return state.getValue(SHAFT_FACE);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Direction shaft = context.getClickedFace().getOpposite();
        Direction front = context.getHorizontalDirection().getOpposite();
        if (shaft.getAxis().isHorizontal()) {
            for (Direction look : context.getNearestLookingDirections()) {
                if (look.getAxis() != shaft.getAxis()) {
                    front = look.getOpposite();
                    break;
                }
            }
        }
        return defaultBlockState().setValue(SHAFT_FACE, shaft)
                .setValue(BlockStateProperties.FACING, context.isSecondaryUseActive() ? front.getOpposite() : front);
    }

    @Override
    public BlockState getRotatedBlockState(BlockState state, Direction clickedFace) {
        var facing = BlockStateProperties.FACING;
        BlockState rotated = super.getRotatedBlockState(state, clickedFace);
        // Let Create rotate both directions around the same clicked axis.
        BlockState shaftAsFacing = state.setValue(facing, shaftFace(state));
        Direction shaft = super.getRotatedBlockState(shaftAsFacing, clickedFace).getValue(facing);
        return rotated.setValue(SHAFT_FACE, shaft);
    }

    @Override
    public BlockState transform(BlockState state, StructureTransform transform) {
        return StorageConnections.remap(state, direction ->
                transform.rotateFacing(transform.mirror == null ? direction : transform.mirrorFacing(direction)));
    }
}
