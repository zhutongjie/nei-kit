package cr.chromapie.neikit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;

import codechicken.nei.ItemStackAmount;
import codechicken.nei.PositionedStack;
import codechicken.nei.bookmark.BookmarkItem;
import codechicken.nei.bookmark.BookmarkItem.BookmarkItemType;
import codechicken.nei.recipe.Recipe.RecipeId;
import codechicken.nei.recipe.StackInfo;
import codechicken.nei.recipe.chain.RecipeChainMath;

public class MaterialChain extends RecipeChainMath {
    protected static final int ON_HAND = -1;
    private static final int SOURCE = -2;
    private final Set<String> fluidHandlers = new HashSet<>();
    final List<MachineFluids.Withdrawal> reservedFluids = new ArrayList<>();
    MachineFluids machines = MachineFluids.EMPTY;
    private Map<BookmarkItem, Long> loaded = Collections.emptyMap();
    protected BookmarkItem current;

    public MaterialChain(List<BookmarkItem> chain, Set<RecipeId> collapsed) {
        super(ChainRecipe.snapshot(chain), collapsed);
        prepareInputs(ingredientsByRecipe);
        for (BookmarkItem input : recipeIngredients) {
            if (!input.emptyFactor() && StackInfo.isFluidDisplayItem(input.itemStack)) {
                fluidHandlers.add(input.recipeId.getHandlerName());
            }
        }
    }

    // Allocate required items first. Only the remaining containers may supply tank inputs.
    static void prepareInputs(Map<RecipeId, List<BookmarkItem>> definitions) {
        restoreSettings(definitions);
        Comparator<BookmarkItem> order = Comparator.comparing((BookmarkItem item) -> StackInfo.isFluidDisplayItem(item.itemStack))
                .thenComparingInt(item -> item.permutations.size());
        definitions.values().forEach(inputs -> inputs.sort(order));
    }

    // Condensed NEI trees can omit settings from the bookmark rows. Restore them
    // only in the local recipe definition, so batching and display use the same keys.
    static void restoreSettings(Map<RecipeId, List<BookmarkItem>> definitions) {
        definitions.forEach((recipe, inputs) -> {
            if (!machineRecipe(recipe.getHandlerName()) || inputs.isEmpty()) return;
            for (ItemStack raw : recipe.getIngredients()) {
                if (raw == null || raw.stackSize != 0 || StackInfo.isFluidDisplayItem(raw)) continue;
                if (inputs.stream().anyMatch(input -> input.itemStack.isItemEqual(raw)
                        || input.permutations.values().stream().anyMatch(raw::isItemEqual))) continue;
                inputs.add(BookmarkItem.builder(inputs.get(0).groupId, raw).recipeId(recipe)
                        .type(BookmarkItemType.INGREDIENT).factor(0)
                        .permutations(BookmarkItem.Builder.generatePermutations(raw)).build());
            }
        });
    }

    MaterialChain(MaterialChain plan) {
        super(Collections.emptyList(), Collections.emptySet());
        initialItems.addAll(plan.initialItems);
        ingredientsByRecipe.putAll(plan.ingredientsByRecipe);
        machines = plan.machines;
    }

    public Set<String> fluidHandlers() {
        return fluidHandlers;
    }

    List<BookmarkItem> inputs(RecipeId recipe) {
        return ingredientsByRecipe.getOrDefault(recipe, Collections.emptyList());
    }

    static boolean machineRecipe(String handler) {
        return handler != null && (handler.startsWith("gt.recipe.") || handler.startsWith("gtnl.recipe."));
    }

    // A grouped operation must use the same non-consumed tools, including circuit metadata and NBT.
    static boolean sameSetup(RecipeId first, List<BookmarkItem> left, RecipeId next, List<BookmarkItem> right) {
        String handler = first.getHandlerName();
        if (!machineRecipe(handler) || !handler.equals(next.getHandlerName())
                || left.size() != right.size() || !singleMaterial(left) || !singleMaterial(right)) return false;
        if (left.size() == 1) return true;
        if (left.size() == 2) {
            BookmarkItem a = left.get(left.get(0).emptyFactor() ? 0 : 1);
            BookmarkItem b = right.get(right.get(0).emptyFactor() ? 0 : 1);
            return StackInfo.equalItemAndNBT(a.itemStack, b.itemStack, true);
        }
        List<BookmarkItem> remaining = new ArrayList<>(right);
        for (BookmarkItem tool : left) {
            if (!tool.emptyFactor()) continue;
            boolean found = false;
            for (int i = 0; i < remaining.size(); i++) {
                BookmarkItem other = remaining.get(i);
                if (other.emptyFactor() && StackInfo.equalItemAndNBT(tool.itemStack, other.itemStack, true)) {
                    remaining.remove(i);
                    found = true;
                    break;
                }
            }
            if (!found) return false;
        }
        return true;
    }

    private static boolean singleMaterial(List<BookmarkItem> inputs) {
        int materials = 0;
        for (BookmarkItem input : inputs) {
            if (StackInfo.isFluidDisplayItem(input.itemStack)) return false;
            if (!input.emptyFactor()) {
                materials++;
            } else {
                for (ItemStack variant : input.permutations.values()) {
                    if (!StackInfo.equalItemAndNBT(input.itemStack, variant, true)) return false;
                }
            }
        }
        return materials == 1;
    }

    protected void countStock(ItemStackAmount held, Iterable<ItemStack> source, MachineFluids fluids) {
        initialItems.clear();
        for (ItemStack stack : held.values()) addStock(stack, ON_HAND);
        int slot = 0;
        for (ItemStack stack : source) addStock(stack, SOURCE - slot++);
        machines = fluids;
        reservedFluids.clear();
        refresh();
    }

    private void addStock(ItemStack stack, int group) {
        BookmarkItem item = stockItem(group, stack);
        if (item != null) initialItems.add(item);
    }

    static BookmarkItem stockItem(int group, ItemStack stack) {
        if (stack == null || stack.stackSize <= 0 || StackInfo.isFluidDisplayItem(stack)) return null;
        return StackInfo.isFluidContainer(stack) ? new StoredItem(group, stack)
                : new ChainRecipe.Entry(BookmarkItem.of(group, stack));
    }

    public static boolean matchesForm(BookmarkItem source, BookmarkItem input) {
        if (source.type == BookmarkItemType.RESULT
                && StackInfo.isFluidDisplayItem(source.itemStack) != StackInfo.isFluidDisplayItem(input.itemStack)) return false;
        return acceptsContainer(input, source.itemStack);
    }

    public static boolean acceptsContainer(BookmarkItem input, ItemStack stack) {
        if (!StackInfo.isFluidContainer(input.itemStack)) return true;
        if (StackInfo.isFluidDisplayItem(stack)) return false;
        if (StackInfo.equalItemAndNBT(input.itemStack, stack, true)) return true;
        for (ItemStack variant : input.permutations.values()) {
            if (variant == input.itemStack || !StackInfo.equalItemAndNBT(variant, stack, true)) continue;
            // A same-fluid key may have overwritten the required item in a native NEI bookmark.
            FluidStack primary = StackInfo.getFluid(input.itemStack);
            return primary == null || !primary.isFluidEqual(StackInfo.getFluid(variant));
        }
        return false;
    }

    private static final class StoredItem extends BookmarkItem {
        private Boolean shareable;

        private StoredItem(int group, ItemStack stack) {
            super(group, stack.stackSize, 1, PositionedStack.CHANCE_FULL, stack,
                    Builder.generatePermutations(stack), null, BookmarkItemType.ITEM);
        }

        private boolean canShare() {
            if (fluidCellAmount <= 1 || itemStack.stackSize > 1 && itemStack.getMaxStackSize() > 1
                    || !(itemStack.getItem() instanceof IFluidContainerItem)) {
                return false;
            }
            if (shareable == null) {
                ItemStack single = itemStack.copy();
                single.stackSize = 1;
                FluidStack drained = ((IFluidContainerItem) single.getItem()).drain(single, 1, false);
                shareable = drained != null && drained.amount == 1 && drained.isFluidEqual(StackInfo.getFluid(single));
            }
            return shareable;
        }

        @Override
        public boolean containsItems(BookmarkItem input) {
            return super.containsItems(input) && acceptsContainer(input, itemStack);
        }
    }

    @Override
    protected void prepareIngredients(RecipeId recipe, long crafts, List<RecipeId> visited) {
        Map<BookmarkItem, Long> outer = loaded;
        loaded = null;
        try {
            super.prepareIngredients(recipe, crafts, visited);
        } finally {
            loaded = outer;
        }
    }

    @Override
    protected void calculateSuitableRecipe(BookmarkItem input, long crafts, List<RecipeId> visited) {
        BookmarkItem outer = current;
        current = input;
        if (loaded == null && StackInfo.isFluidDisplayItem(input.itemStack)) {
            MachineFluids.Claim claim = machines.choose(input.recipeId, inputs(input.recipeId), crafts, reservedFluids,
                    initialItems, requiredAmount);
            loaded = claim == null ? Collections.emptyMap() : claim.loaded;
            if (claim != null) reservedFluids.addAll(claim.withdrawals);
        }
        Long amount = loaded == null ? null : loaded.get(input);
        if (amount != null) {
            initialItems.add(0, BookmarkItem.builder(visited.size(), input.itemStack).factor(amount).multiplier(1).build());
        }
        try {
            super.calculateSuitableRecipe(input, crafts, visited);
        } finally {
            if (amount != null) requiredAmount.remove(initialItems.remove(0));
            current = outer;
        }
    }

    @Override
    protected long addRequiredAmount(BookmarkItem item, long amount, long maximum, List<ItemStack> returns) {
        long remaining = super.addRequiredAmount(item, amount, maximum, returns);
        if (item instanceof StoredItem && amount > remaining && StackInfo.isFluidDisplayItem(current.itemStack)) {
            if (item.groupId <= SOURCE && current.type == BookmarkItemType.INGREDIENT) {
                usedFluid(SOURCE - item.groupId, current, amount - remaining);
            }
            reserveContainer(item, requiredAmount);
        }
        return remaining;
    }

    static void reserveContainer(BookmarkItem item, Map<BookmarkItem, Long> required) {
        if (!(item instanceof StoredItem)) return;
        long used = required.getOrDefault(item, 0L);
        if (used % item.fluidCellAmount != 0 && !((StoredItem) item).canShare()) {
            required.put(item, item.getStackSize(used) * item.fluidCellAmount);
        }
    }

    protected void usedFluid(int slot, BookmarkItem input, long amount) {}

    @Override
    protected boolean hasContainerItem(ItemStack stack) {
        return super.hasContainerItem(stack) && !(StackInfo.isFluidContainer(stack) && StackInfo.getFluid(stack) != null);
    }

    @Override
    protected ContainerItemResult getToolsContainerItems(ItemStack stack, long crafts) {
        ContainerItemResult result = super.getToolsContainerItems(stack, crafts);
        result.containerItem = null;
        return result;
    }
}
