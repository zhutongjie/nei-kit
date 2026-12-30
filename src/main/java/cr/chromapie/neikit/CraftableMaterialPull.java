package cr.chromapie.neikit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import appeng.api.storage.data.IAEItemStack;
import appeng.client.gui.implementations.GuiMEMonitorable;
import appeng.client.me.ItemRepo;
import codechicken.nei.BookmarkContainerInfo;
import codechicken.nei.ItemPanels;
import codechicken.nei.ItemStackAmount;
import codechicken.nei.api.IBookmarkContainerHandler;
import codechicken.nei.bookmark.BookmarkGrid;
import codechicken.nei.bookmark.BookmarkGroup;
import codechicken.nei.bookmark.BookmarkItem;
import codechicken.nei.bookmark.BookmarkItem.BookmarkItemType;
import codechicken.nei.recipe.Recipe.RecipeId;
import codechicken.nei.recipe.StackInfo;
import codechicken.nei.recipe.chain.RecipeChainMath;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.relauncher.ReflectionHelper;
import cr.chromapie.neikit.preparation.Preparation;
import cr.chromapie.neikit.preparation.PreparationClient;

public final class CraftableMaterialPull {
    private static CraftableMaterialPull pending;
    private final GuiContainer gui;
    private final GuiScreen screen;
    private final BookmarkGrid grid;
    private final int groupId;
    private final BookmarkGroup group;
    private final MaterialChain chain;
    private String machine;
    private RecipeId selectedRecipe;

    private CraftableMaterialPull(BookmarkGrid grid, int groupId, GuiContainer gui) {
        this.gui = gui;
        screen = gui.mc.currentScreen;
        this.grid = grid;
        this.groupId = groupId;
        group = grid.getGroup(groupId);
        chain = new MaterialChain(new ArrayList<>(new TreeMap<>(grid.createChainItems(groupId)).values()),
                group.collapsedRecipes);
    }

    public static boolean groupingEnabled() {
        return Settings.batchMachines;
    }

    public static boolean supports(GuiContainer gui) {
        return gui != null && (Preparation.enabled && PreparationClient.isPreparationScreen(gui)
                || BookmarkContainerInfo.getBookmarkContainerHandler(gui) != null);
    }

    public static void pull(BookmarkGrid grid, int groupId, GuiContainer gui) {
        pending = new CraftableMaterialPull(grid, groupId, gui);
        if (pending.chain.fluidHandlers().isEmpty()) finish(MachineFluids.EMPTY, false);
    }

    public static void pullRecipe(BookmarkGrid grid, int groupId, GuiContainer gui, String machine) {
        pending = new CraftableMaterialPull(grid, groupId, gui);
        pending.machine = machine;
        if (pending.chain.fluidHandlers().isEmpty()) finish(MachineFluids.EMPTY, false);
    }

    public static void treeChanged(BookmarkGrid grid) {
        if (pending != null && pending.grid == grid) pending = null;
    }

    static Set<String> fluidHandlers() {
        return pending == null ? Collections.emptySet() : pending.chain.fluidHandlers();
    }

    static void finish(MachineFluids fluids, boolean awaitingProbe) {
        CraftableMaterialPull request = pending;
        if (request == null) return;
        Minecraft mc = request.gui.mc;
        if (mc.currentScreen != request.screen || mc.thePlayer == null
                || request.grid.getGroup(request.groupId) != request.group || request.group.crafting == null) {
            pending = null;
            return;
        }
        if (awaitingProbe) return;
        pending = null;
        request.execute(fluids);
    }

    private void execute(MachineFluids fluids) {
        boolean taking = Preparation.enabled && PreparationClient.isPreparationScreen(gui);
        ItemStackAmount held = Backpack.count(gui.mc.thePlayer.inventory.mainInventory);
        ItemStackAmount source = new ItemStackAmount();
        if (Preparation.enabled) PreparationClient.addStock(taking ? source : held);
        if (!taking) {
            IBookmarkContainerHandler handler = BookmarkContainerInfo.getBookmarkContainerHandler(gui);
            if (handler == null) return;
            boolean read = Preparation.enabled && PreparationClient.readStorageSlots(gui, source);
            if (!read && !(Loader.isModLoaded("appliedenergistics2") && Terminal.read(gui, chain, source))) {
                source.addAll(handler.getStorageStacks(gui));
            }
        }
        ItemStackAmount materials = taking
                ? select(chain, held, source, fluids, gui.mc.thePlayer.inventory.mainInventory, machine,
                        recipe -> selectedRecipe = recipe)
                : select(chain, held, source, fluids);
        if (materials.isEmpty()) {
            Diagnostics.info("Pull no_batch source=" + (taking ? "preparation" : "storage") + " filter=" + machine);
            if (taking) PreparationClient.notice("no_batch");
            return;
        }
        Diagnostics.info("Pull source=" + (taking ? "preparation" : "storage") + " types=" + materials.size()
                + " mainOnly=" + (taking && Settings.mainInventoryOnly));
        if (Diagnostics.detailed()) {
            for (ItemStack stack : materials.values()) {
                Diagnostics.detail("Pull item=" + Diagnostics.item(stack) + " count=" + stack.stackSize);
            }
        }
        if (taking ? PreparationClient.pullRound(gui, materials, selectedRecipe, held, source)
                : Preparation.enabled && PreparationClient.pull(gui, materials)) {
            ItemPanels.bookmarkPanel.clearTooltips();
            return;
        }
        if (taking) return;
        List<BookmarkItem> items = new ArrayList<>();
        for (ItemStack stack : materials.values()) items.add(BookmarkItem.of(groupId, stack));
        ItemPanels.bookmarkPanel.pullBookmarkItems(RecipeChainMath.of(items, Collections.emptySet()), false);
    }

    private static final class Terminal {
        static boolean read(GuiContainer gui, MaterialChain chain, ItemStackAmount source) {
            if (!(gui instanceof GuiMEMonitorable)) return false;
            Object repo = ReflectionHelper.getPrivateValue(GuiMEMonitorable.class, (GuiMEMonitorable) gui, "repo");
            if (!(repo instanceof ItemRepo)) return false;
            if (!((ItemRepo) repo).hasPower()) return true;
            Iterable<?> entries = ReflectionHelper.getPrivateValue(ItemRepo.class, (ItemRepo) repo, "list");
            Set<Item> types = new HashSet<>();
            for (BookmarkItem input : chain.recipeIngredients) {
                for (ItemStack variant : input.permutations.values()) types.add(variant.getItem());
            }
            for (BookmarkItem result : chain.recipeResults) types.add(result.itemStack.getItem());
            boolean fluids = !chain.fluidHandlers().isEmpty();
            for (Object entry : entries) {
                if (!(entry instanceof IAEItemStack)) continue;
                IAEItemStack item = (IAEItemStack) entry;
                if (item.getStackSize() <= 0) continue;
                if (types.contains(item.getItem())) {
                    source.add(item.getItemStack(), item.getStackSize());
                } else if (fluids) {
                    ItemStack stack = item.getItemStack();
                    if (StackInfo.isFluidContainer(stack)) source.add(stack, item.getStackSize());
                }
            }
            return true;
        }
    }

    static ItemStackAmount selectRecipe(MaterialChain chain, ItemStackAmount player, ItemStackAmount container,
            MachineFluids fluids, String machine, ItemStack[] inventory) {
        return select(chain, player, container, fluids, inventory, machine, null);
    }

    static ItemStackAmount select(MaterialChain chain, ItemStackAmount player, ItemStackAmount container,
            MachineFluids fluids) {
        return select(chain, player, container, fluids, null, null, null);
    }

    private static ItemStackAmount select(MaterialChain chain, ItemStackAmount player, ItemStackAmount container,
            MachineFluids fluids, ItemStack[] inventory, String machine,
            java.util.function.Consumer<RecipeId> selected) {
        ItemStackAmount materials = new ItemStackAmount();
        if (chain.outputRecipes.isEmpty() || container.isEmpty()) {
            return materials;
        }
        chain.countStock(player, container.values(), fluids);

        Map<RecipeId, Long> pending = new LinkedHashMap<>();
        for (BookmarkItem result : chain.recipeResults) {
            if (result.getMultiplier() > 0) {
                pending.putIfAbsent(result.recipeId, result.getMultiplier());
            }
        }
        List<RecipeId> order = new ArrayList<>();
        Set<RecipeId> visited = new HashSet<>();
        for (RecipeId recipe : pending.keySet()) {
            addInDependencyOrder(recipe, chain, pending, visited, order);
        }

        PhysicalStock stock = new PhysicalStock(chain);
        StackInfo.pauseItemDamageSound(true);
        try {
            if (inventory == null) {
                // Pulling missing stock from external storage still covers the whole tree.
                for (RecipeId recipe : order) stock.reserve(recipe, pending.get(recipe));
                return stock.materials(stock.reserved);
            }

            Map<RecipeId, Integer> depths = withdrawalDepths(chain, order);
            // Apply the filter after measuring the whole tree. Intervening machines still
            // determine which of two recipes for the selected machine comes first.
            if (machine != null) order.removeIf(recipe -> !machine.equals(recipe.getHandlerName()));
            Comparator<RecipeId> priority = Comparator.<RecipeId>comparingInt(depths::get).reversed();
            if (Settings.preferCarried && !player.isEmpty()) {
                PhysicalStock carried = new PhysicalStock(player, Collections.emptyMap());
                Map<RecipeId, Double> scores = new HashMap<>();
                for (RecipeId recipe : order) {
                    scores.put(recipe, carried.match(recipe, chain.inputs(recipe)).score());
                }
                priority = priority.thenComparing(Comparator.<RecipeId>comparingDouble(scores::get).reversed());
            }
            order.sort(priority);
            // NEI has already combined shared downstream demand in each recipe multiplier.
            // All compatible recipes share the same reservation, including the last free backpack slot.
            RecipeId picked = null;
            Reservation empty = stock.reserved;
            Map<RecipeId, Reservation> covered = new LinkedHashMap<>();
            int level = -1;
            for (RecipeId recipe : order) {
                if (depths.get(recipe) != level) {
                    // One click can combine siblings, never a component and its parent.
                    if (picked != null) break;
                    level = depths.get(recipe);
                    covered.clear();
                }
                if (picked != null) {
                    if (canShare(chain, picked, recipe)) stock.fitRounds(recipe, pending.get(recipe), inventory);
                    continue;
                }
                // Fully carried steps still consume stock within their own group. Other groups
                // are independent candidates until the first actual withdrawal is selected.
                RecipeId group = recipe;
                for (RecipeId previous : covered.keySet()) {
                    if (canShare(chain, previous, recipe)) {
                        group = previous;
                        break;
                    }
                }
                stock.reserved = covered.getOrDefault(group, empty);
                if (stock.fitRounds(recipe, pending.get(recipe), inventory)) {
                    if (stock.materials(stock.reserved).isEmpty()) covered.put(group, stock.reserved);
                    else picked = recipe;
                }
            }
            if (picked != null && selected != null) selected.accept(picked);
        } finally {
            StackInfo.pauseItemDamageSound(false);
        }
        return stock.materials(stock.reserved);
    }

    // The dependency walk emits producers before consumers. Traverse it backwards
    // so a shared component inherits its deepest path from any unfinished output.
    private static Map<RecipeId, Integer> withdrawalDepths(MaterialChain chain, List<RecipeId> order) {
        Map<RecipeId, Integer> depth = new HashMap<>();
        for (RecipeId recipe : order) depth.put(recipe, 0);
        for (int i = order.size() - 1; i >= 0; i--) {
            RecipeId recipe = order.get(i);
            int next = depth.get(recipe) + 1;
            for (BookmarkItem input : chain.inputs(recipe)) {
                if (input.emptyFactor()) continue;
                BookmarkItem producer = chain.preferredItems.get(input);
                if (producer != null && !recipe.equals(producer.recipeId) && depth.containsKey(producer.recipeId)) {
                    depth.merge(producer.recipeId, next, Math::max);
                }
            }
        }
        return depth;
    }

    private static boolean canShare(MaterialChain chain, RecipeId first, RecipeId next) {
        if (MaterialChain.machineRecipe(first.getHandlerName()) || MaterialChain.machineRecipe(next.getHandlerName())) {
            return Settings.batchMachines && MaterialChain.sameSetup(first, chain.inputs(first), next, chain.inputs(next));
        }
        return StackInfo.equalItemAndNBT(first.getResult(), next.getResult(), true);
    }

    private static void addInDependencyOrder(RecipeId recipe, MaterialChain chain, Map<RecipeId, Long> pending,
            Set<RecipeId> visited, List<RecipeId> order) {
        if (!visited.add(recipe)) {
            return;
        }
        for (BookmarkItem ingredient : chain.inputs(recipe)) {
            if (ingredient.emptyFactor()) continue;
            BookmarkItem producer = chain.preferredItems.get(ingredient);
            if (producer != null && pending.containsKey(producer.recipeId)) {
                addInDependencyOrder(producer.recipeId, chain, pending, visited, order);
            }
        }
        order.add(recipe);
    }

    static final class PhysicalStock extends MaterialChain {
        private Reservation reserved = new Reservation(0, Collections.emptyMap(), Collections.emptyList(), Collections.emptyList());
        private boolean missing;

        PhysicalStock(MaterialChain chain) {
            super(chain);
        }

        PhysicalStock(ItemStackAmount inventory, Map<RecipeId, List<BookmarkItem>> inputs) {
            super(Collections.emptyList(), Collections.emptySet());
            countStock(inventory, Collections.emptyList(), MachineFluids.EMPTY);
            ingredientsByRecipe.putAll(inputs);
        }

        private Match evaluating;

        static final class Match {
            boolean complete;
            int kinds;
            int matched;
            ItemStack firstMissing;
            long missingAmount;
            double quantities;

            double score() {
                // Reward more distinct matches, discount missing kinds, and weight each input equally.
                return kinds == 0 ? 0 : (matched + quantities) * matched / kinds;
            }
        }

        Match match(RecipeId recipe, List<BookmarkItem> inputs) {
            ingredientsByRecipe.put(recipe, inputs);
            return match(recipe);
        }

        Match match(RecipeId recipe) {
            Match result = new Match();
            evaluating = result;
            try {
                result.complete = !inputs(recipe).isEmpty() && canReserve(recipe, 1);
                return result;
            } finally {
                evaluating = null;
            }
        }

        private ItemStackAmount materials(Reservation reservation) {
            ItemStackAmount result = new ItemStackAmount();
            for (BookmarkItem item : initialItems) {
                long amount = reservation.amounts.getOrDefault(item, 0L);
                if (item.groupId != MaterialChain.ON_HAND && amount > 0) result.add(item.getItemStack(amount));
            }
            return result;
        }

        // Each probe starts from the same stock and includes only whole crafts of this recipe.
        boolean fitRounds(RecipeId recipe, long maximum, ItemStack[] inventory) {
            Reservation candidate = WholeRounds.best(maximum, count -> {
                Reservation attempt = tryReserve(recipe, count);
                return attempt != null && cr.chromapie.neikit.preparation.StockMoves.fits(inventory, materials(attempt),
                        Settings.mainInventoryOnly)
                        ? attempt : null;
            });
            if (Diagnostics.detailed()) {
                Diagnostics.detail("Batch machine=" + recipe.getHandlerName() + " output=" + Diagnostics.item(recipe.getResult())
                        + " planned=" + maximum + " fit=" + (candidate == null ? 0 : candidate.rounds)
                        + (candidate == null ? missing ? " missing_inputs" : " no_room" : ""));
            }
            if (candidate == null) return false;
            reserved = candidate;
            return true;
        }

        long reserve(RecipeId recipe, long crafts) {
            Reservation best = WholeRounds.best(crafts, count -> tryReserve(recipe, count));
            if (best == null) return 0;
            reserved = best;
            return best.rounds;
        }

        long carriedRounds(RecipeId recipe, long limit) {
            // The one-round match has already succeeded.
            if (limit <= 1) return limit;
            return WholeRounds.best(limit, n -> n == 1 || canReserve(recipe, n) ? n : null);
        }

        private Reservation tryReserve(RecipeId recipe, long crafts) {
            if (!canReserve(recipe, crafts)) return null;
            return new Reservation(crafts, new HashMap<>(requiredAmount), new ArrayList<>(containerItemsInventory),
                    new ArrayList<>(reservedFluids));
        }

        // Scoring and counting rounds do not commit anything, so they need no stock snapshot.
        private boolean canReserve(RecipeId recipe, long crafts) {
            requiredAmount.clear();
            requiredAmount.putAll(reserved.amounts);
            containerItemsInventory.clear();
            for (ItemStack tool : reserved.tools) {
                containerItemsInventory.add(tool.copy());
            }
            reservedFluids.clear();
            reservedFluids.addAll(reserved.fluids);
            missing = false;
            prepareIngredients(recipe, crafts, Collections.emptyList());
            return !missing;
        }

        @Override
        protected void calculateSuitableRecipe(BookmarkItem input, long crafts, List<RecipeId> visited) {
            if (!missing || evaluating != null) super.calculateSuitableRecipe(input, crafts, visited);
        }

        @Override
        protected long addRequiredAmount(BookmarkItem item, long amount, long maximum, List<ItemStack> containers) {
            return item.type == BookmarkItemType.ITEM ? super.addRequiredAmount(item, amount, maximum, containers) : amount;
        }

        @Override
        protected void calculationStepTrigger(BookmarkItem ingredient, BookmarkItem producer, long requested,
                long containers, long inventory, long outstanding, long produced) {
            missing |= outstanding > 0;
            if (evaluating == null || requested <= 0) return;
            evaluating.kinds++;
            if (outstanding > 0 && evaluating.firstMissing == null) {
                evaluating.firstMissing = ingredient.itemStack;
                evaluating.missingAmount = ingredient.getStackSize(outstanding);
            }
            long held = requested - outstanding;
            if (held <= 0) return;
            evaluating.matched++;
            // Include surplus stock so 8 ingots ranks closer to 8 than to 1. The reservation
            // already accounts for substitutions, fluid containers and overlapping inputs.
            for (BookmarkItem item : initialItems) {
                if (item.containsItems(ingredient)) {
                    held += Math.max(0L, item.getAmount() - requiredAmount.getOrDefault(item, 0L));
                }
            }
            evaluating.quantities += (double) Math.min(held, requested) / Math.max(held, requested);
        }
    }

    private static final class Reservation {
        final long rounds;
        final Map<BookmarkItem, Long> amounts;
        final List<ItemStack> tools;
        final List<MachineFluids.Withdrawal> fluids;

        Reservation(long rounds, Map<BookmarkItem, Long> amounts, List<ItemStack> tools,
                List<MachineFluids.Withdrawal> fluids) {
            this.rounds = rounds;
            this.amounts = amounts;
            this.tools = tools;
            this.fluids = fluids;
        }
    }
}
