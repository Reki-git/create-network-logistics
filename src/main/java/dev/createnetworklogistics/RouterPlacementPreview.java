package dev.createnetworklogistics;

import net.createmod.catnip.outliner.Outliner;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

final class RouterPlacementPreview {
    private static final int IN_RANGE = 0x75E397;
    private static final int OUT_OF_RANGE = 0xF46659;
    private static final int UPLINK_COVERAGE = 0xFFC477;
    private static final int OVERVIEW_HEIGHT = 84;
    private enum Outline { UPLINK_COVERAGE, COVERAGE, HEIGHT_SLICE, UPLINK, PLACEMENT }
    private record BoundPreview(ClientLevel level, NetworkPackets.RouterPreview data, long expiresAt) {}
    private record Coverage(Vec3 center, double uplink, double uplinkHeight, double binding, double bindingHeight,
                            int bindingColor, boolean stale) {
        boolean separate() { return uplink != binding || uplinkHeight != bindingHeight; }
        int uplinkColor() { return separate() ? UPLINK_COVERAGE : bindingColor; }
    }
    private static BoundPreview cached;
    private static Coverage coveragePreview;

    static void receive(NetworkPackets.RouterPreview preview) {
        var level = Minecraft.getInstance().level;
        if (level != null && level.dimension().location().equals(preview.dimension())) {
            cached = new BoundPreview(level, preview, level.getGameTime() + 24);
        }
    }

    static void tick(Minecraft client) {
        var player = client.player;
        var level = client.level;
        if (cached != null && cached.level() != level) {
            cached = null;
        }
        if (player == null || level == null || client.screen != null || player.isSpectator()) {
            clear();
            return;
        }
        InteractionHand hand = player.getMainHandItem().getItem() instanceof RouterItem
                ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
        ItemStack stack = player.getItemInHand(hand);
        if (!(stack.getItem() instanceof RouterItem router)) {
            clear();
            return;
        }

        BlockHitResult hit = client.hitResult instanceof BlockHitResult blockHit && blockHit.getType() == HitResult.Type.BLOCK
                ? blockHit : null;
        NetworkNode hovered = player.isShiftKeyDown() && hit != null
                && level.getBlockEntity(hit.getBlockPos()) instanceof NetworkNode candidate && router.acceptsUplink(candidate)
                ? candidate : null;
        var binding = RouterItem.binding(stack);
        var last = cached != null && cached.data().target().equals(binding) ? cached : null;
        var preview = last != null ? last.data() : binding == null ? null : RouterItem.rememberedPreview(stack, binding);
        if (preview != null && !level.dimension().location().equals(preview.dimension())) {
            preview = null;
        }
        if (hovered == null && preview == null) {
            clear();
            return;
        }

        var outliner = Outliner.getInstance();
        Vec3 center = hovered != null ? WorldPositions.project(level, Vec3.atCenterOf(hovered.pos())) : preview.center();
        double uplinkRange = hovered != null ? hovered.type().range : preview.width();
        boolean beacon = hovered != null ? hovered.type().family == DeviceType.Family.BEACON : preview.beacon();
        boolean ticker = router.type().family == DeviceType.Family.TICKER;
        double coverage = ticker ? uplinkRange : Math.min(router.type().range, uplinkRange);
        double height = ticker ? uplinkRange : Routes.attachmentHeight(router.type(), uplinkRange, beacon);
        double uplinkHeight = beacon ? Double.POSITIVE_INFINITY : uplinkRange;
        var placement = hit != null && hovered == null ? new BlockPlaceContext(player, hand, stack, hit) : null;
        Vec3 point = placement == null ? null : WorldPositions.project(level, Vec3.atCenterOf(placement.getClickedPos()));
        double sliceY = point == null ? WorldPositions.project(level, player.position()).y : point.y;
        boolean live = hovered != null || last != null && level.getGameTime() <= last.expiresAt();
        boolean online = hovered != null ? hovered.entity().getBlockState().getValue(PoweredDeviceBlock.ACTIVE)
                && hovered.settings().accessible(player.getUUID()) : live && preview.online();
        int color = online ? IN_RANGE : OUT_OF_RANGE;
        coveragePreview = new Coverage(center, uplinkRange, uplinkHeight, coverage, height, color, !live);
        outliner.showAABB(Outline.UPLINK, box(center, 0.52)).colored(color).lineWidth(0.045f);
        if (coveragePreview.separate() && Double.isFinite(uplinkRange)) {
            outliner.showAABB(Outline.UPLINK_COVERAGE, rangeBox(center, uplinkRange, uplinkHeight, sliceY))
                    .colored(UPLINK_COVERAGE).lineWidth(0.04f);
        } else {
            outliner.remove(Outline.UPLINK_COVERAGE);
        }
        if (Double.isFinite(coverage)) {
            outliner.showAABB(Outline.COVERAGE, rangeBox(center, coverage, height, sliceY)).colored(color).lineWidth(0.025f);
        } else {
            outliner.remove(Outline.COVERAGE);
        }
        if (placement != null && placement.canPlace()) {
            boolean canBind = online && Routes.within(coverage, height, center, point);
            outliner.showAABB(Outline.PLACEMENT, box(point, 0.5)).colored(canBind ? IN_RANGE : OUT_OF_RANGE).lineWidth(0.04f);
        } else {
            outliner.remove(Outline.PLACEMENT);
        }
        if (point != null && Double.isFinite(coverage) && Double.isFinite(height)) {
            double y = Math.clamp(point.y, center.y - height / 2, center.y + height / 2);
            outliner.showAABB(Outline.HEIGHT_SLICE, rangeBox(center, coverage, Double.POSITIVE_INFINITY, y))
                    .colored(color).lineWidth(0.028f);
        } else {
            outliner.remove(Outline.HEIGHT_SLICE);
        }
    }

    static void renderOverview(Minecraft client, GuiGraphics graphics) {
        if (coveragePreview == null || client.screen != null || client.options.hideGui || client.player == null) {
            return;
        }
        Coverage coverage = coveragePreview;
        Vec3 viewer = client.gameRenderer.getMainCamera().getPosition();
        Vec3 offsetFromCenter = viewer.subtract(coverage.center());
        double renderDistance = client.options.getEffectiveRenderDistance() * 16d;
        boolean drawMap = needsOverview(offsetFromCenter, coverage.uplink(), coverage.uplinkHeight(), renderDistance)
                || needsOverview(offsetFromCenter, coverage.binding(), coverage.bindingHeight(), renderDistance);
        Component uplink = Component.translatable(coverage.stale() ? "logistics.gui.last_uplink_coverage" : "logistics.gui.uplink_coverage")
                .append(MapCoverage.label(coverage.uplink(), coverage.uplinkHeight()));
        Component binding = Component.translatable("logistics.gui.binding_coverage")
                .append(MapCoverage.label(coverage.binding(), coverage.bindingHeight()));
        int textWidth = coverage.separate() ? Math.max(client.font.width(uplink), client.font.width(binding)) : client.font.width(uplink);
        int width = Math.max(drawMap ? 112 : 0, textWidth + 12);
        int x = Math.max(4, graphics.guiWidth() - width - 8);
        int y = 8;
        int headerHeight = coverage.separate() ? 28 : 17;
        graphics.fill(x, y, x + width, y + headerHeight + (drawMap ? OVERVIEW_HEIGHT + 4 : 0), 0xD5101918);
        graphics.drawString(client.font, uplink, x + 6, y + 4, 0xFF000000 | coverage.uplinkColor(), false);
        if (coverage.separate()) {
            graphics.drawString(client.font, binding, x + 6, y + 15, 0xFF000000 | coverage.bindingColor(), false);
        }
        if (!drawMap) {
            return;
        }
        int mapX = x + 4;
        int mapY = y + headerHeight;
        int mapWidth = width - 8;
        int centerX = mapX + mapWidth / 2;
        int centerY = mapY + OVERVIEW_HEIGHT / 2;
        double finiteRange = Double.isFinite(coverage.uplink()) ? coverage.uplink() : coverage.binding();
        double scale = Double.isFinite(finiteRange) ? MapCoverage.inspectionScale(finiteRange, OVERVIEW_HEIGHT)
                : MapCoverage.inspectionScale(DeviceType.DIAMOND_MECHANICAL_BEACON.range, OVERVIEW_HEIGHT);
        int uplinkColor = 0xFF000000 | coverage.uplinkColor();
        MapCoverage.draw(graphics, mapX, mapY, mapWidth, OVERVIEW_HEIGHT, 0, 0, scale, coverage.uplink(), uplinkColor);
        if (coverage.separate()) {
            MapCoverage.draw(graphics, mapX, mapY, mapWidth, OVERVIEW_HEIGHT, 0, 0, scale,
                    coverage.binding(), 0xFF000000 | coverage.bindingColor());
        }
        graphics.fill(centerX, centerY, centerX + 1, centerY + 1, uplinkColor);
        Vec3 offset = WorldPositions.project(client.player.level(), client.player.position()).subtract(coverage.center());
        double playerX = offset.x * scale;
        double playerZ = offset.z * scale;
        if (Math.abs(playerX) < mapWidth / 2d - 4 && Math.abs(playerZ) < OVERVIEW_HEIGHT / 2d - 4) {
            int px = centerX + (int) Math.round(playerX);
            int pz = centerY + (int) Math.round(playerZ);
            graphics.fill(px - 3, pz, px + 4, pz + 1, 0xFFF5F4EB);
            graphics.fill(px, pz - 3, px + 1, pz + 4, 0xFFF5F4EB);
        }
    }

    static boolean needsOverview(Vec3 cameraOffset, double uplinkWidth, double height, double renderDistance) {
        double half = uplinkWidth / 2;
        double dy = Double.isInfinite(height) ? 0 : Math.abs(cameraOffset.y) + height / 2;
        Vec3 farCorner = new Vec3(Math.abs(cameraOffset.x) + half, dy,
                Math.abs(cameraOffset.z) + half);
        return farCorner.lengthSqr() >= renderDistance * renderDistance;
    }

    private static AABB rangeBox(Vec3 center, double width, double height, double y) {
        double half = width / 2;
        double bottom = Double.isInfinite(height) ? y - 0.005 : center.y - height / 2;
        double top = Double.isInfinite(height) ? y + 0.005 : center.y + height / 2;
        return new AABB(center.x - half, bottom, center.z - half, center.x + half, top, center.z + half);
    }

    private static AABB box(Vec3 center, double half) {
        return new AABB(center, center).inflate(half);
    }

    private static void clear() {
        coveragePreview = null;
        var outliner = Outliner.getInstance();
        for (Outline outline : Outline.values()) {
            outliner.remove(outline);
        }
    }

    private RouterPlacementPreview() {}
}
