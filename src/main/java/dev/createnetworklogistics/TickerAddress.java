package dev.createnetworklogistics;

import com.simibubi.create.content.logistics.box.PackageItem;
import java.util.regex.Pattern;
import net.minecraft.world.item.ItemStack;

record TickerAddress(String name, Pattern regex) {
    static TickerAddress compile(String name, boolean regex) {
        return new TickerAddress(name, regex ? Pattern.compile(name) : null);
    }

    boolean matches(ItemStack box) {
        return PackageItem.isPackage(box) && matchesAddress(PackageItem.getAddress(box));
    }

    boolean matchesAddress(String address) {
        if (name.isBlank() || address.isBlank()) {
            return false;
        }
        if (regex == null) {
            return name.equals(address);
        }
        if (address.length() > 256) {
            return false;
        }
        try {
            return regex.matcher(new BoundedAddress(address, new int[]{16_384})).matches();
        } catch (MatchLimit | StackOverflowError ignored) {
            return false;
        }
    }

    private record BoundedAddress(String value, int[] remaining) implements CharSequence {
        @Override public int length() { return value.length(); }

        @Override
        public char charAt(int index) {
            if (--remaining[0] < 0) {
                throw new MatchLimit();
            }
            return value.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new BoundedAddress(value.substring(start, end), remaining);
        }
    }

    private static final class MatchLimit extends RuntimeException {
        MatchLimit() { super(null, null, false, false); }
    }
}
