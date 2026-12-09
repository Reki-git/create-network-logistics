package dev.createnetworklogistics;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapedRecipe;

final class CraftingPlanner {
    record Placement(int index, int playerSlot, ItemStack sample) {}
    private record Supply(int slot, ItemStack item) {}
    private record Cell(int index, Ingredient ingredient, List<Integer> candidates) {}
    private record Crafted(ItemStack carried, int count) {}

    static ItemStack finish(ServerPlayer player, SimpleContainer grid, ResourceLocation expected, boolean bulk, ItemStack carried) {
        return craft(player, grid, expected, bulk ? -1 : 0, carried).carried();
    }

    static int finishBatch(ServerPlayer player, SimpleContainer grid, ResourceLocation expected, int limit) {
        return craft(player, grid, expected, limit, ItemStack.EMPTY).count();
    }

    private static Crafted craft(ServerPlayer player, SimpleContainer grid, ResourceLocation expected, int limit, ItemStack carried) {
        boolean bulk = limit != 0;
        int total = 0;
        while (true) {
            CraftingInput.Positioned positioned = CraftingInput.ofPositioned(3, 3, grid.getItems());
            CraftingInput input = positioned.input();
            var recipe = pickRecipe(player, input, expected);
            if (recipe == null) {
                break;
            }
            expected = recipe.id();
            ItemStack crafted = recipe.value().assemble(input, player.registryAccess());
            if (crafted.isEmpty() || (bulk ? total + crafted.getCount() > (limit < 0 ? crafted.getMaxStackSize() : limit)
                    || inventorySpace(player, crafted) < crafted.getCount()
                    : !carried.isEmpty() && (!ItemStack.isSameItemSameComponents(crafted, carried)
                    || carried.getCount() + crafted.getCount() > carried.getMaxStackSize()))) {
                break;
            }
            var remainder = recipe.value().getRemainingItems(input);
            for (int i = 0; i < input.size(); i++) {
                int slot = (i / input.width() + positioned.top()) * 3 + i % input.width() + positioned.left();
                if (!input.getItem(i).isEmpty()) {
                    grid.removeItem(slot, 1);
                }
                ItemStack returned = remainder.get(i).copy();
                if (!returned.isEmpty()) {
                    if (grid.getItem(slot).isEmpty()) {
                        grid.setItem(slot, returned);
                    } else {
                        player.getInventory().add(returned);
                        NetworkWorld.get(player.serverLevel()).transfers.recover(player.getUUID(), returned);
                    }
                }
            }
            total += crafted.getCount();
            crafted.onCraftedBy(player.level(), player, crafted.getCount());
            player.awardRecipes(List.of(recipe));
            if (!bulk) {
                return new Crafted(crafted.copyWithCount(carried.getCount() + crafted.getCount()), total);
            }
            player.getInventory().add(crafted);
            NetworkWorld.get(player.serverLevel()).transfers.recover(player.getUUID(), crafted);
        }
        return new Crafted(carried, total);
    }

    static int inventorySpace(ServerPlayer player, ItemStack stack) {
        return inventorySpace(player.getInventory().items, stack);
    }

    static int inventorySpace(List<ItemStack> storage, ItemStack stack) {
        int space = 0;
        for (ItemStack current : storage) {
            if (current.isEmpty()) {
                space += stack.getMaxStackSize();
            } else if (ItemStack.isSameItemSameComponents(current, stack)) {
                space += Math.max(0, current.getMaxStackSize() - current.getCount());
            }
        }
        return space;
    }

    @SuppressWarnings("unchecked")
    private static RecipeHolder<CraftingRecipe> pickRecipe(ServerPlayer player, CraftingInput input, ResourceLocation expected) {
        var level = player.serverLevel();
        if (expected == null) {
            return level.getRecipeManager().getRecipeFor(RecipeType.CRAFTING, input, level).orElse(null);
        }
        var holder = level.getRecipeManager().byKey(expected).orElse(null);
        return holder != null && holder.value() instanceof CraftingRecipe recipe && recipe.matches(input, level)
                ? (RecipeHolder<CraftingRecipe>) holder : null;
    }

    static List<Placement> plan(CraftingRecipe recipe, SimpleContainer grid, ServerPlayer player,
                                List<StorageNetwork.Stock> remote) {
        if (recipe.matches(CraftingInput.of(3, 3, grid.getItems()), player.serverLevel())) {
            return List.of();
        }
        if (recipe.getIngredients().isEmpty() || recipe.getIngredients().size() > 9) {
            return null;
        }
        List<Supply> supplies = new ArrayList<>();
        for (int slot = 0; slot < player.getInventory().items.size(); slot++) {
            ItemStack stack = player.getInventory().items.get(slot);
            if (!stack.isEmpty()) {
                supplies.add(new Supply(slot, stack));
            }
        }
        for (StorageNetwork.Stock stock : remote) {
            supplies.add(new Supply(-1, stock.stack().copyWithCount((int) Math.min(stock.count(), 9))));
        }
        List<Ingredient[]> layouts = recipe instanceof ShapedRecipe shaped ? shaped(shaped) : shapeless(recipe, grid);
        for (Ingredient[] layout : layouts) {
            List<Placement> candidate = layout(layout, grid, supplies);
            if (candidate != null) {
                List<ItemStack> simulated = new ArrayList<>(grid.getItems());
                candidate.forEach(change -> simulated.set(change.index, change.sample));
                if (recipe.matches(CraftingInput.of(3, 3, simulated), player.level())) {
                    return candidate;
                }
            }
        }
        return null;
    }

    static List<Placement> topUp(List<Placement> base, SimpleContainer grid, ServerPlayer player,
                                  List<StorageNetwork.Stock> remote, int wanted) {
        if (wanted <= 1) {
            return base;
        }
        var pattern = new ArrayList<>(grid.getItems());
        for (Placement placement : base) {
            pattern.set(placement.index, placement.sample);
        }
        wanted = Math.min(wanted, pattern.stream().filter(stack -> !stack.isEmpty()).mapToInt(ItemStack::getMaxStackSize)
                .min().orElse(1));
        for (int quantity = wanted; quantity >= 1; quantity--) {
            List<Placement> result = supply(pattern, grid, player, remote, quantity);
            if (result != null) {
                return result;
            }
        }
        return base;
    }

    private static List<Placement> supply(List<ItemStack> pattern, SimpleContainer grid, ServerPlayer player,
                                           List<StorageNetwork.Stock> remote, int quantity) {
        int[] localCounts = player.getInventory().items.stream().mapToInt(ItemStack::getCount).toArray();
        long[] remoteCounts = remote.stream().mapToLong(StorageNetwork.Stock::count).toArray();
        var changes = new ArrayList<Placement>();
        for (int index = 0; index < pattern.size(); index++) {
            ItemStack sample = pattern.get(index);
            if (sample.isEmpty()) {
                continue;
            }
            if (sample.getMaxStackSize() < quantity) {
                return null;
            }
            int missing = quantity - grid.getItem(index).getCount();
            for (int slot = 0; slot < localCounts.length && missing > 0; slot++) {
                if (localCounts[slot] > 0 && ItemStack.isSameItemSameComponents(sample, player.getInventory().getItem(slot))) {
                    int amount = Math.min(missing, localCounts[slot]);
                    changes.add(new Placement(index, slot, sample.copyWithCount(amount)));
                    localCounts[slot] -= amount;
                    missing -= amount;
                }
            }
            for (int slot = 0; slot < remoteCounts.length && missing > 0; slot++) {
                if (remoteCounts[slot] > 0 && ItemStack.isSameItemSameComponents(sample, remote.get(slot).stack())) {
                    int amount = (int) Math.min(missing, remoteCounts[slot]);
                    changes.add(new Placement(index, -1, sample.copyWithCount(amount)));
                    remoteCounts[slot] -= amount;
                    missing -= amount;
                }
            }
            if (missing > 0) {
                return null;
            }
        }
        return changes;
    }

    private static List<Ingredient[]> shaped(ShapedRecipe recipe) {
        List<Ingredient[]> results = new ArrayList<>();
        for (int y = 0; y <= 3 - recipe.getHeight(); y++) {
            for (int x = 0; x <= 3 - recipe.getWidth(); x++) {
                for (boolean mirror : new boolean[]{false, true}) {
                    Ingredient[] layout = new Ingredient[9];
                    Arrays.fill(layout, Ingredient.EMPTY);
                    for (int row = 0; row < recipe.getHeight(); row++) {
                        for (int col = 0; col < recipe.getWidth(); col++) {
                            int source = mirror ? recipe.getWidth() - col - 1 : col;
                            layout[(y + row) * 3 + x + col] = recipe.getIngredients().get(row * recipe.getWidth() + source);
                        }
                    }
                    results.add(layout);
                }
            }
        }
        return results;
    }

    private static List<Ingredient[]> shapeless(CraftingRecipe recipe, SimpleContainer grid) {
        List<Ingredient[]> result = new ArrayList<>();
        Ingredient[] layout = new Ingredient[9];
        Arrays.fill(layout, Ingredient.EMPTY);
        int[] attempts = {512};
        bindPresent(0, grid, new ArrayList<>(recipe.getIngredients()), layout, result, attempts);
        return result;
    }

    private static void bindPresent(int slot, SimpleContainer grid, List<Ingredient> remaining, Ingredient[] layout,
                                    List<Ingredient[]> result, int[] attempts) {
        if (--attempts[0] < 0 || result.size() >= 32) {
            return;
        }
        if (slot == 9) {
            Ingredient[] complete = layout.clone();
            int next = 0;
            for (int empty = 0; empty < 9 && next < remaining.size(); empty++) {
                if (grid.getItem(empty).isEmpty()) {
                    complete[empty] = remaining.get(next++);
                }
            }
            if (next == remaining.size()) {
                result.add(complete);
            }
            return;
        }
        ItemStack existing = grid.getItem(slot);
        if (existing.isEmpty()) {
            bindPresent(slot + 1, grid, remaining, layout, result, attempts);
            return;
        }
        for (int candidate = 0; candidate < remaining.size(); candidate++) {
            Ingredient ingredient = remaining.get(candidate);
            if (ingredient.test(existing)) {
                remaining.remove(candidate);
                layout[slot] = ingredient;
                bindPresent(slot + 1, grid, remaining, layout, result, attempts);
                layout[slot] = Ingredient.EMPTY;
                remaining.add(candidate, ingredient);
            }
        }
    }

    private static List<Placement> layout(Ingredient[] layout, SimpleContainer grid, List<Supply> supplies) {
        List<Cell> missing = new ArrayList<>();
        int[] available = supplies.stream().mapToInt(supply -> supply.item.getCount()).toArray();
        for (int index = 0; index < layout.length; index++) {
            Ingredient ingredient = layout[index];
            ItemStack existing = grid.getItem(index);
            if (!existing.isEmpty()) {
                if (ingredient.isEmpty() || !ingredient.test(existing)) {
                    return null;
                }
            } else if (!ingredient.isEmpty()) {
                List<Integer> sources = new ArrayList<>();
                for (int i = 0; i < supplies.size(); i++) {
                    if (ingredient.test(supplies.get(i).item)) {
                        sources.add(i);
                    }
                }
                if (sources.isEmpty()) {
                    return null;
                }
                missing.add(new Cell(index, ingredient, sources));
            }
        }
        missing.sort(Comparator.comparingInt(cell -> cell.candidates.size()));
        List<Placement> changes = new ArrayList<>();
        return assign(missing, 0, supplies, available, changes, new int[]{4096}) ? changes : null;
    }

    private static boolean assign(List<Cell> cells, int index, List<Supply> supplies, int[] available,
                                  List<Placement> changes, int[] attempts) {
        if (index == cells.size()) {
            return true;
        }
        if (--attempts[0] < 0) {
            return false;
        }
        Cell cell = cells.get(index);
        for (int candidate : cell.candidates) {
            Supply supply = supplies.get(candidate);
            if (available[candidate] > 0) {
                available[candidate]--;
                changes.add(new Placement(cell.index, supply.slot, supply.item.copyWithCount(1)));
                if (assign(cells, index + 1, supplies, available, changes, attempts)) {
                    return true;
                }
                changes.removeLast();
                available[candidate]++;
            }
        }
        return false;
    }

    private CraftingPlanner() {}
}
