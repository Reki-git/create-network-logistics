package dev.createnetworklogistics;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;

final class MapCoverage {
    static final int BACKGROUND = 0xFF18211D;
    static final int GRID = 0xFF253A37;
    static final int MAJOR_GRID = 0xFF3D5650;
    static final int CURSOR = 0xFFECE0C9;
    static final int MARKER_BORDER = 0xFF0D120F;

    @FunctionalInterface
    interface GridLine {
        void draw(boolean vertical, int pixel, int color);
    }

    static void drawGrid(GuiGraphics graphics, int x, int y, int width, int height,
                         double centerX, double centerZ, double scale) {
        grid(x, y, width, height, centerX, centerZ, scale, (vertical, pixel, color) -> {
            if (vertical) {
                graphics.fill(pixel, y, pixel + 1, y + height, color);
            } else {
                graphics.fill(x, pixel, x + width, pixel + 1, color);
            }
        });
    }

    static void grid(int x, int y, int width, int height, double centerX, double centerZ, double scale, GridLine line) {
        if (!(scale > 0) || !Double.isFinite(scale)) {
            return;
        }
        if (16 * scale >= 5) {
            gridAxis(x, width, centerX, scale, 16, true, GRID, line);
            gridAxis(y, height, centerZ, scale, 16, false, GRID, line);
        }
        double majorStep = 256;
        while (majorStep * scale < 5) {
            majorStep *= 16;
        }
        gridAxis(x, width, centerX, scale, majorStep, true, MAJOR_GRID, line);
        gridAxis(y, height, centerZ, scale, majorStep, false, MAJOR_GRID, line);
    }

    private static void gridAxis(int start, int length, double center, double scale, double step,
                                 boolean vertical, int color, GridLine line) {
        double midpoint = length / 2d;
        double world = Math.ceil((center - midpoint / scale) / step) * step;
        for (double pixel = midpoint + (world - center) * scale; pixel < length; pixel += step * scale) {
            line.draw(vertical, start + (int) pixel, color);
        }
    }

    static void draw(GuiGraphics graphics, CompoundTag row, int x, int y, int width, int height,
                     double centerX, double centerZ, double scale, int color) {
        double range = range(row);
        if (range > 0) {
            draw(graphics, x, y, width, height, row.getDouble("X") - centerX, row.getDouble("Z") - centerZ, scale, range, color);
        }
    }

    static void draw(GuiGraphics graphics, int x, int y, int width, int height, double dx, double dz, double scale,
                     double range, int color) {
        if (Double.isInfinite(range)) {
            for (int column = x + 1; column < x + width - 1; column += 6) {
                int end = Math.min(column + 3, x + width - 1);
                graphics.fill(column, y + 1, end, y + 2, color);
                graphics.fill(column, y + height - 2, end, y + height - 1, color);
            }
            for (int row = y + 1; row < y + height - 1; row += 6) {
                int end = Math.min(row + 3, y + height - 1);
                graphics.fill(x + 1, row, x + 2, end, color);
                graphics.fill(x + width - 2, row, x + width - 1, end, color);
            }
        } else {
            double half = range / 2;
            int left = x + width / 2 + (int) Math.floor((dx - half) * scale);
            int right = x + width / 2 + (int) Math.ceil((dx + half) * scale);
            int top = y + height / 2 + (int) Math.floor((dz - half) * scale);
            int bottom = y + height / 2 + (int) Math.ceil((dz + half) * scale);
            graphics.fill(left, top, right, bottom, (color & 0xFFFFFF) | 0x28000000);
            outline(graphics, left, top, right, bottom, color);
        }
    }

    static double range(CompoundTag row) {
        return row.getBoolean("GlobalRange") ? Double.POSITIVE_INFINITY : row.getDouble("Range");
    }

    static Component label(double range) {
        if (Double.isInfinite(range)) {
            return Component.translatable("logistics.gui.coverage_unlimited");
        }
        int width = (int) range;
        return Component.translatable("logistics.gui.coverage_size", width, width, width);
    }

    static Component label(double width, double height) {
        if (Double.isInfinite(width) || width == height) {
            return label(width);
        }
        int horizontal = (int) width;
        return Double.isInfinite(height) ? Component.translatable("logistics.gui.coverage_flat", horizontal, horizontal)
                : Component.translatable("logistics.gui.coverage_rect", horizontal, horizontal, (int) height);
    }

    static double inspectionScale(double range, int height) {
        double span = range >= DeviceType.BRASS_MECHANICAL_BEACON.range
                ? Math.max(range, DeviceType.DIAMOND_MECHANICAL_BEACON.range) : range;
        return (height - 12) / span;
    }

    private static void outline(GuiGraphics graphics, int x, int y, int right, int bottom, int color) {
        graphics.fill(x, y, right, y + 1, color);
        graphics.fill(x, bottom - 1, right, bottom, color);
        graphics.fill(x, y, x + 1, bottom, color);
        graphics.fill(right - 1, y, right, bottom, color);
    }

    private MapCoverage() {}
}
