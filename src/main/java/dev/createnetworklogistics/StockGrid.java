package dev.createnetworklogistics;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.fluids.FluidStack;

final class StockGrid {
    private static final int PITCH = NetworkMenu.SLOT_SIZE;
    private static final String[] ITEM_UNITS = {"", "K", "M", "G", "T", "P", "E"};
    private static final String[] FLUID_UNITS = {"mB", "B", "KB", "MB", "GB", "TB", "PB"};
    static final int WIDTH = NetworkMenu.STOCK_COLUMNS * PITCH;
    static final int HEIGHT = NetworkMenu.STOCK_ROWS * PITCH;

    private record Cell(ItemStack stack, FluidStack fluid, long count, boolean infinite, long priming) {
        boolean inputOnly() { return count == 0 && priming > 0; }
    }

    private ListTag source;
    private List<Cell> cells = List.of();

    static int cellAt(int left, int top, double x, double y) {
        double column = x - left;
        double row = y - top;
        if (column < 0 || row < 0 || column >= WIDTH || row >= HEIGHT) {
            return -1;
        }
        return (int) (row / PITCH) * NetworkMenu.STOCK_COLUMNS + (int) (column / PITCH);
    }

    void render(GuiGraphics graphics, Font font, ListTag rows, int left, int top, int hovered) {
        read(rows);
        for (int i = 0; i < NetworkMenu.STOCK_COLUMNS * NetworkMenu.STOCK_ROWS; i++) {
            int x = left + i % NetworkMenu.STOCK_COLUMNS * PITCH;
            int y = top + i / NetworkMenu.STOCK_COLUMNS * PITCH;
            drawSlot(graphics, x, y, i == hovered);
            if (i < cells.size()) {
                Cell cell = cells.get(i);
                boolean fluid = !cell.fluid.isEmpty();
                if (fluid) {
                    drawFluid(graphics, cell.fluid, x + 1, y + 1);
                } else {
                    graphics.renderItem(cell.stack, x + 1, y + 1);
                    if (!cell.infinite && cell.count > 1 && cell.count < 1000) {
                        graphics.renderItemDecorations(font, cell.stack, x + 1, y + 1, "");
                    }
                }
                if (cell.infinite || fluid || cell.count > 1) {
                    String count = cell.infinite ? "∞" : cell.inputOnly() ? "×"
                            : fluid ? formatFluidAmount(cell.count) : formatCount(cell.count);
                    int width = font.width(count);
                    float scale = Math.min(0.5f, (PITCH - 4f) / Math.max(1, width));
                    if (fluid) {
                        graphics.enableScissor(x + 1, y + 1, x + PITCH - 1, y + PITCH - 1);
                    }
                    graphics.pose().pushPose();
                    graphics.pose().translate(x + PITCH - 2, y + PITCH - 1, 200);
                    graphics.pose().scale(scale, scale, 1f);
                    graphics.drawString(font, count, -width, -font.lineHeight, cell.inputOnly() ? 0xFFFFAA55 : 0xFFFFFFFF, !fluid);
                    graphics.pose().popPose();
                    if (fluid) {
                        graphics.disableScissor();
                    }
                }
            }
        }
    }

    private static void drawFluid(GuiGraphics graphics, FluidStack fluid, int x, int y) {
        var extension = IClientFluidTypeExtensions.of(fluid.getFluid());
        var texture = extension.getStillTexture(fluid);
        var sprite = texture == null ? null : Minecraft.getInstance().getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(texture);
        int color = extension.getTintColor(fluid);
        if (sprite == null || sprite.contents().name().equals(MissingTextureAtlasSprite.getLocation())) {
            graphics.fill(x + 2, y + 2, x + 14, y + 14, color | 0xFF000000);
            return;
        }
        int alpha = color >>> 24;
        graphics.blit(x, y, 0, 16, 16, sprite, (color >> 16 & 255) / 255f, (color >> 8 & 255) / 255f,
                (color & 255) / 255f, alpha == 0 ? 1f : alpha / 255f);
    }

    static void drawSlot(GuiGraphics graphics, int x, int y, boolean hovered) {
        graphics.fill(x, y, x + PITCH, y + PITCH, 0xFF30241B);
        graphics.fill(x + 1, y + 1, x + PITCH, y + PITCH, 0xFF977653);
        graphics.fill(x + 1, y + 1, x + PITCH - 1, y + PITCH - 1, hovered ? 0xFF785841 : 0xFF513E30);
    }

    void tooltip(GuiGraphics graphics, Font font, int index, int mouseX, int mouseY) {
        if (index < 0 || index >= cells.size()) {
            return;
        }
        Cell cell = cells.get(index);
        String amount = cell.fluid.isEmpty() ? NumberFormat.getIntegerInstance().format(cell.count) : formatFluidAmount(cell.count);
        Component count = cell.infinite ? cell.count == Long.MAX_VALUE ? Component.translatable("logistics.gui.infinite_supply")
                : Component.translatable("logistics.gui.infinite_available", amount)
                : Component.translatable("logistics.gui.stock_count", amount);
        if (!cell.fluid.isEmpty()) {
            var details = new ArrayList<Component>();
            details.add(cell.fluid.getHoverName());
            if (!cell.inputOnly()) {
                details.add(count);
            }
            if (cell.priming > 0) {
                details.add(Component.translatable("logistics.gui.fluid_tank_priming", formatFluidAmount(cell.priming))
                        .withStyle(ChatFormatting.GOLD));
            }
            graphics.renderTooltip(font, details, Optional.empty(), mouseX, mouseY);
            return;
        }
        if (cell.stack.isEmpty()) {
            return;
        }
        List<Component> details = new ArrayList<>(Screen.getTooltipFromItem(Minecraft.getInstance(), cell.stack));
        details.add(count);
        graphics.renderTooltip(font, details, Optional.empty(), cell.stack, mouseX, mouseY);
    }

    private void read(ListTag rows) {
        var level = Minecraft.getInstance().level;
        if (source == rows || level == null) {
            return;
        }
        var contents = new ArrayList<Cell>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.getCompound(i);
            contents.add(new Cell(ItemStack.parseOptional(level.registryAccess(), row.getCompound("Stack")),
                    FluidStack.parseOptional(level.registryAccess(), row.getCompound("Fluid")), row.getLong("Count"),
                    row.getBoolean("Infinite"), row.getLong("Priming")));
        }
        source = rows;
        cells = contents;
    }

    static String formatCount(long count) {
        return formatAmount(count, ITEM_UNITS);
    }

    static String formatFluidAmount(long amount) {
        return formatAmount(amount, FLUID_UNITS);
    }

    private static String formatAmount(long amount, String[] units) {
        long unitSize = 1;
        int unit = 0;
        while (amount / unitSize >= 1000) {
            unitSize *= 1000;
            unit++;
        }
        long whole = amount / unitSize;
        String suffix = units[unit];
        if (unit == 0 || whole >= 100) {
            return whole + suffix;
        }
        long remainder = amount % unitSize;
        int fraction = (int) (remainder / (unitSize / 100));
        if (whole >= 10 || fraction % 10 == 0) {
            fraction /= 10;
            return fraction == 0 ? whole + suffix : whole + "." + fraction + suffix;
        }
        return whole + (fraction < 10 ? ".0" : ".") + fraction + suffix;
    }
}
