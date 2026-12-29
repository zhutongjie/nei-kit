package cr.chromapie.neikit;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import codechicken.nei.ItemStackAmount;
import codechicken.nei.PositionedStack;
import codechicken.nei.bookmark.BookmarkItem;
import codechicken.nei.bookmark.BookmarkItem.BookmarkItemType;
import codechicken.nei.recipe.GuiCraftingRecipe;
import codechicken.nei.recipe.GuiRecipeTab;
import codechicken.nei.recipe.HandlerInfo;
import codechicken.nei.recipe.IRecipeHandler;
import codechicken.nei.recipe.Recipe.RecipeId;
import codechicken.nei.recipe.StackInfo;
import codechicken.nei.recipe.chain.RecipeChainMath;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.registry.GameRegistry;

final class PlanSolver extends RecipeChainMath {
    private static final int PLAYER_STOCK = -1;
    private static final int PREPARATION_STOCK = -2;
    private final Item programmedCircuit = GameRegistry.findItem("gregtech", "gt.integrated_circuit");
    private final Map<RecipeId, Definition> definitions = new IdentityHashMap<>();
    private final Map<RecipeId, Set<RecipeId>> dependencies = new HashMap<>();
    private final Set<RecipeId> waiting = new HashSet<>();
    private final Map<RecipeId, Map<BookmarkItem, Long>> machineShortfalls = new HashMap<>();
    private final Map<RecipeId, Map<BookmarkItem, Long>> machineRequested = new HashMap<>();
    private final Map<BookmarkItem, Long> preparationUsed = new IdentityHashMap<>();
    private final Map<ItemStack, RecipeId> containerOrigins = new IdentityHashMap<>();
    private final Set<ItemStack> preparationTools = Collections.newSetFromMap(new IdentityHashMap<>());
    private BookmarkItem currentInput;
    private RecipeId allocatedTool;
    private boolean allocatingPreparation;

    PlanSolver(List<BookmarkItem> chainItems, Set<RecipeId> collapsedRecipes) {
        super(ChainRecipe.snapshot(chainItems), collapsedRecipes);
    }

    Plan calculate(ItemStackAmount inventory, ItemStackAmount staged) {
        return calculate(inventory, staged, null);
    }

    Plan calculate(ItemStackAmount inventory, ItemStackAmount staged, RecipeId extracted) {
        if (outputRecipes.isEmpty()) {
            return Plan.EMPTY;
        }

        initialItems.clear();
        addStock(inventory, PLAYER_STOCK);
        addStock(staged, PREPARATION_STOCK);
        dependencies.clear();
        waiting.clear();
        machineShortfalls.clear();
        machineRequested.clear();
        preparationUsed.clear();
        containerOrigins.clear();
        preparationTools.clear();
        refresh();

        List<Plan.Step> steps = gatherSteps();
        Map<RecipeId, Plan.Step> crafts = craftSteps();
        if (steps.isEmpty() && crafts.isEmpty()) {
            return Plan.COMPLETE;
        }
        boolean materialsReady = steps.isEmpty();
        List<Plan.Step> blocked = appendInDependencyOrder(steps, crafts);
        boolean workbenchReady = materialsReady && blocked.isEmpty() && allUseWorkbench(crafts.keySet());
        List<Plan.Step> display = new ArrayList<>(steps);
        List<Plan.Step> batch = new ArrayList<>();
        RecipeId preview = prioritize(display, crafts, inventory, extracted, batch);
        return new Plan(steps, blocked, workbenchReady, display, preview, batch);
    }

    private RecipeId prioritize(List<Plan.Step> display, Map<RecipeId, Plan.Step> crafts,
            ItemStackAmount inventory, RecipeId extracted, List<Plan.Step> batch) {
        if (crafts.isEmpty()) return null;
        CraftableMaterialPull.PhysicalStock carried =
                new CraftableMaterialPull.PhysicalStock(inventory, ingredientsByRecipe);
        Plan.Step pinned = crafts.get(extracted);
        for (Map.Entry<RecipeId, Plan.Step> entry : crafts.entrySet()) {
            Plan.Step step = entry.getValue();
            step.recipeId = entry.getKey();
            if (inventory.isEmpty()) continue;
            CraftableMaterialPull.PhysicalStock.Match match = carried.match(step.recipeId);
            step.matchScore = match.score();
            step.missingInput = match.firstMissing;
            step.missingAmount = match.missingAmount;
            if (match.complete) {
                step.carriedCrafts = step.status == Plan.Status.READY ? step.crafts
                        : carried.carriedRounds(step.recipeId, step.crafts);
            }
        }

        // Keep the physical allocation order untouched. Ties keep the original dependency order.
        Plan.Step focus = null;
        int bestRank = Integer.MAX_VALUE;
        for (Plan.Step step : display) {
            if (step.recipeId == null || step.matchScore == 0 && step.carriedCrafts == 0) continue;
            int priority = rank(step, pinned);
            if (priority < bestRank || priority == bestRank && step.matchScore > focus.matchScore) {
                focus = step;
                bestRank = priority;
            }
        }
        if (focus == null) return null;
        batch.add(focus);
        if (Settings.batchMachines && focus.carriedCrafts > 0 && MaterialChain.machineRecipe(focus.handlerId)) {
            carried.reserve(focus.recipeId, focus.carriedCrafts);
            for (Plan.Step step : display) {
                if (step == focus || step.carriedCrafts == 0 || !compatible(focus, step)) continue;
                // Two individually possible products must not spend the same carried stack.
                long reserved = carried.reserve(step.recipeId, step.carriedCrafts);
                if (reserved == 0) continue;
                step.carriedCrafts = reserved;
                batch.add(step);
            }
        }
        display.removeAll(batch);
        display.sort(java.util.Comparator.comparingInt(step -> step.carriedCrafts > 0 ? 0
                : step.status == Plan.Status.STAGED ? 1 : 2));
        display.addAll(0, batch);
        return focus.recipeId;
    }

    private int rank(Plan.Step step, Plan.Step pinned) {
        if (step.carriedCrafts > 0) {
            if (step == pinned) return 0;
            if (Settings.batchMachines && pinned != null && compatible(pinned, step)) return 1;
            return 2;
        }
        return step == pinned ? 3 : 4;
    }

    private boolean compatible(Plan.Step first, Plan.Step other) {
        return MaterialChain.sameSetup(first.recipeId, ingredientsByRecipe.getOrDefault(first.recipeId, Collections.emptyList()),
                other.recipeId, ingredientsByRecipe.getOrDefault(other.recipeId, Collections.emptyList()));
    }

    private void addStock(ItemStackAmount stock, int source) {
        for (ItemStack stack : stock.values()) {
            if (stack != null) initialItems.add(new ChainRecipe.Entry(BookmarkItem.of(source, stack)));
        }
    }

    @Override
    protected void calculateSuitableRecipe(BookmarkItem item, long multiplier, List<RecipeId> visited) {
        BookmarkItem previousInput = currentInput;
        currentInput = item.type == BookmarkItemType.INGREDIENT ? item : null;
        try {
            super.calculateSuitableRecipe(item, multiplier, visited);
        } finally {
            currentInput = previousInput;
        }
    }

    @Override
    protected void calculationStepTrigger(BookmarkItem ingredient, BookmarkItem producer, long requested,
            long containers, long inventory, long outstanding, long produced) {
        RecipeId consumer = ingredient.type == BookmarkItemType.INGREDIENT ? ingredient.recipeId : null;
        if (consumer == null) return;
        if (requested > 0) {
            machineRequested.computeIfAbsent(consumer, key -> new IdentityHashMap<>()).merge(ingredient, requested, Long::sum);
        }
        if (outstanding > 0 || containers > 0) {
            waiting.add(consumer);
            machineShortfalls.computeIfAbsent(consumer, key -> new IdentityHashMap<>())
                    .merge(ingredient, outstanding + containers, Long::sum);
            if (outstanding > 0 && producer != null) {
                require(producer.recipeId);
            }
        }
    }

    @Override
    protected long addRequiredAmount(BookmarkItem item, long amount, long maximum, List<ItemStack> containers) {
        RecipeId previous = allocatedTool;
        boolean wasAllocatingPreparation = allocatingPreparation;
        allocatedTool = item.type == BookmarkItemType.RESULT ? item.recipeId : null;
        allocatingPreparation = item.type == BookmarkItemType.ITEM && item.groupId == PREPARATION_STOCK;
        try {
            long remaining = super.addRequiredAmount(item, amount, maximum, containers);
            if (allocatingPreparation) recordPreparationUse(amount - remaining);
            return remaining;
        } finally {
            allocatedTool = previous;
            allocatingPreparation = wasAllocatingPreparation;
        }
    }

    private void recordPreparationUse(long amount) {
        if (currentInput != null && amount > 0) preparationUsed.merge(currentInput, amount, Long::sum);
    }

    @Override
    protected ContainerItemResult getToolsContainerItems(ItemStack stack, long steps) {
        RecipeId origin = containerOrigins.get(stack);
        ContainerItemResult result = super.getToolsContainerItems(stack, steps);
        boolean fromPreparation = allocatingPreparation || preparationTools.contains(stack);
        if (fromPreparation) {
            if (!allocatingPreparation && currentInput != null) {
                recordPreparationUse((steps - result.leftSteps) * currentInput.fluidCellAmount);
            }
            if (result.stack != null) preparationTools.add(result.stack);
            if (result.containerItem != null) preparationTools.add(result.containerItem);
        }
        if (result.leftSteps < steps) {
            require(origin);
        }
        // A worn tool retains its source. A different returned item comes from the recipe that used it.
        if (result.stack != null) {
            containerOrigins.put(result.stack, containerOrigins.getOrDefault(stack, allocatedTool));
        }
        if (result.containerItem != null) {
            containerOrigins.put(result.containerItem, currentInput == null ? null : currentInput.recipeId);
        }
        return result;
    }

    private void require(RecipeId producer) {
        RecipeId consumer = currentInput == null ? null : currentInput.recipeId;
        if (consumer != null && producer != null && !consumer.equals(producer)) {
            dependencies.computeIfAbsent(consumer, key -> new LinkedHashSet<>()).add(producer);
            waiting.add(consumer);
        }
    }

    private List<Plan.Step> gatherSteps() {
        ItemStackAmount missing = new ItemStackAmount();
        for (BookmarkItem input : recipeIngredients) {
            // Match the NEI tree's missing-ingredient section, including alternative stacks and fluid cells.
            if (requiredAmount.containsKey(preferredItems.get(input))) {
                continue;
            }
            long amount = requiredAmount.getOrDefault(input, input.getAmount());
            if (amount > 0) {
                missing.add(input.itemStack, input.getStackSize(amount));
            }
        }
        List<Plan.Step> steps = new ArrayList<>();
        missing.entrySet().forEach(entry -> {
            ItemStack stack = StackInfo.loadFromNBT(entry.getKey(), 0);
            if (stack != null) {
                Plan.Product item = new Plan.Product(stack, entry.getValue(), false);
                steps.add(new Plan.Step(item));
            }
        });
        return steps;
    }

    // Recipe inputs are stable for this solver. Stock, status, and translated labels are not.
    private final class Definition {
        final List<ItemStack> circuits;
        final List<ItemStack> tools;
        final List<MachineReadiness.OrderedInput> ordered;
        final List<List<ItemStack>> inputs;
        final int color;

        Definition(RecipeId recipe) {
            circuits = circuits(recipe);
            tools = reusableItems(recipe);
            ordered = orderedInputs(recipe);
            inputs = sortInputs(recipe, ordered);
            color = Plan.recipeColor(recipe);
        }
    }

    private Map<RecipeId, Plan.Step> craftSteps() {
        Map<String, String> titles = new HashMap<>();
        Map<RecipeId, List<BookmarkItem>> outputs = new LinkedHashMap<>();
        for (BookmarkItem result : recipeResults) {
            if (!result.emptyFactor() && result.getMultiplier() > 0) {
                outputs.computeIfAbsent(result.recipeId, key -> new ArrayList<>()).add(result);
            }
        }
        Map<RecipeId, Plan.Step> crafts = new LinkedHashMap<>();
        outputs.forEach((recipe, results) -> {
            List<Plan.Product> products = new ArrayList<>();
            long times = results.get(0).getMultiplier();
            for (BookmarkItem result : results) {
                Plan.Product item = new Plan.Product(result.getItemStack(0), result.getStackSize(),
                        result.chance != PositionedStack.CHANCE_FULL);
                if (StackInfo.equalItemAndNBT(result.itemStack, recipe.getResult(), true)) {
                    products.add(0, item);
                } else {
                    products.add(item);
                }
            }
            List<MachineReadiness.Demand> demands = machineDemands(recipe);
            Plan.Status status = waiting.contains(recipe) ? Plan.Status.WAITING
                    : demands.stream().anyMatch(input -> input.staged > 0) ? Plan.Status.STAGED : Plan.Status.READY;
            String handlerId = recipe.getHandlerName();
            Definition definition = definitions.computeIfAbsent(recipe, Definition::new);
            String title = titles.computeIfAbsent(handlerId, RecipeMachines::title);
            crafts.put(recipe, new Plan.Step(status, times, handlerId, title, definition.circuits, definition.tools,
                    products, demands, definition.ordered, definition.inputs, definition.color));
        });
        return crafts;
    }

    private List<List<ItemStack>> sortInputs(RecipeId recipe, List<MachineReadiness.OrderedInput> ordered) {
        List<List<ItemStack>> inputs = new ArrayList<>();
        for (MachineReadiness.OrderedInput input : ordered) {
            if (input.item == null || input.perCraft == 0 && input.item.getItem() == programmedCircuit) continue;
            inputs.add(sortVariants(input.alternatives, input.perCraft));
        }
        if (inputs.isEmpty()) {
            for (BookmarkItem input : ingredientsByRecipe.getOrDefault(recipe, Collections.emptyList())) {
                if (input.emptyFactor() && input.itemStack.getItem() == programmedCircuit) continue;
                inputs.add(sortVariants(input.permutations.values(), input.getStackSize(input.factor)));
            }
        }
        return inputs;
    }

    private static List<ItemStack> sortVariants(Iterable<ItemStack> variants, long amount) {
        List<ItemStack> copies = new ArrayList<>();
        for (ItemStack variant : variants) {
            ItemStack stack = variant.copy();
            stack.stackSize = (int) Math.max(0, Math.min(Integer.MAX_VALUE, amount));
            copies.add(stack);
        }
        return copies;
    }

    private List<MachineReadiness.OrderedInput> orderedInputs(RecipeId recipe) {
        if (!GregTechRecipes.ASSEMBLY_LINE.equals(recipe.getHandlerName()) || !Loader.isModLoaded("gregtech")) {
            return Collections.emptyList();
        }
        return GregTechRecipes.orderedInputs(recipe);
    }

    private List<MachineReadiness.Demand> machineDemands(RecipeId recipe) {
        Map<BookmarkItem, Long> shortages = machineShortfalls.getOrDefault(recipe, Collections.emptyMap());
        Map<BookmarkItem, Long> requested = machineRequested.getOrDefault(recipe, Collections.emptyMap());
        List<MachineReadiness.Demand> demands = new ArrayList<>();
        for (BookmarkItem input : ingredientsByRecipe.getOrDefault(recipe, Collections.emptyList())) {
            demands.add(new MachineReadiness.Demand(input, requested.getOrDefault(input, 0L),
                    shortages.getOrDefault(input, 0L), preparationUsed.getOrDefault(input, 0L)));
        }
        return demands;
    }

    private List<ItemStack> circuits(RecipeId recipe) {
        Map<Integer, ItemStack> settings = new LinkedHashMap<>();
        for (BookmarkItem input : ingredientsByRecipe.getOrDefault(recipe, Collections.emptyList())) {
            ItemStack stack = input.itemStack;
            // NEI retains zero-count circuits. GregTech uses metadata 0 through 24 for their settings.
            if (stack.getItem() == programmedCircuit) {
                int setting = stack.getItemDamage();
                if (setting >= 0 && setting <= 24 && input.permutations.values().stream()
                        .allMatch(variant -> variant.getItem() == programmedCircuit && variant.getItemDamage() == setting)) {
                    settings.computeIfAbsent(setting, key -> icon(stack));
                }
            }
        }
        return new ArrayList<>(settings.values());
    }

    private List<ItemStack> reusableItems(RecipeId recipe) {
        List<ItemStack> items = new ArrayList<>();
        for (BookmarkItem input : ingredientsByRecipe.getOrDefault(recipe, Collections.emptyList())) {
            ItemStack stack = input.itemStack;
            if (input.emptyFactor() && stack.getItem() != programmedCircuit && !StackInfo.isFluidDisplayItem(stack)
                    && items.stream().noneMatch(item -> StackInfo.equalItemAndNBT(item, stack, true))) {
                items.add(icon(stack));
            }
        }
        return items;
    }

    private static ItemStack icon(ItemStack stack) {
        ItemStack icon = stack.copy();
        icon.stackSize = 1;
        return icon;
    }

    private static boolean allUseWorkbench(Set<RecipeId> recipes) {
        Set<String> workbenchHandlers = Stream.concat(GuiCraftingRecipe.craftinghandlers.stream(),
                        GuiCraftingRecipe.serialCraftingHandlers.stream())
                .filter(PlanSolver::usesWorkbenchOverlay)
                .map(GuiRecipeTab::getHandlerInfo)
                .filter(info -> info != GuiRecipeTab.DEFAULT_HANDLER_INFO)
                .map(HandlerInfo::getHandlerName)
                .collect(Collectors.toSet());
        return recipes.stream().allMatch(recipe -> workbenchHandlers.contains(recipe.getHandlerName()));
    }

    private static boolean usesWorkbenchOverlay(IRecipeHandler handler) {
        String overlay = handler.getOverlayIdentifier();
        return "crafting".equals(overlay) || "crafting2x2".equals(overlay);
    }

    private List<Plan.Step> appendInDependencyOrder(List<Plan.Step> steps, Map<RecipeId, Plan.Step> crafts) {
        Map<RecipeId, Integer> pending = new LinkedHashMap<>();
        Map<RecipeId, List<RecipeId>> dependents = new HashMap<>();
        for (RecipeId recipe : crafts.keySet()) {
            int count = 0;
            for (RecipeId dependency : dependencies.getOrDefault(recipe, Collections.emptySet())) {
                if (crafts.containsKey(dependency)) {
                    dependents.computeIfAbsent(dependency, key -> new ArrayList<>()).add(recipe);
                    count++;
                }
            }
            pending.put(recipe, count);
        }
        Deque<RecipeId> available = new ArrayDeque<>();
        pending.forEach((recipe, count) -> {
            if (count == 0) {
                available.addLast(recipe);
            }
        });
        while (!available.isEmpty()) {
            RecipeId recipe = available.removeFirst();
            steps.add(crafts.get(recipe));
            pending.remove(recipe);
            for (RecipeId dependent : dependents.getOrDefault(recipe, Collections.emptyList())) {
                if (pending.merge(dependent, -1, Integer::sum) == 0) {
                    available.addLast(dependent);
                }
            }
        }
        List<Plan.Step> blocked = new ArrayList<>();
        for (RecipeId recipe : pending.keySet()) {
            blocked.add(crafts.get(recipe));
        }
        return blocked;
    }
}
