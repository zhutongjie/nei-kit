package cr.chromapie.neikit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import net.minecraft.item.ItemStack;

import codechicken.nei.ItemStackAmount;
import codechicken.nei.bookmark.BookmarkItem;
import codechicken.nei.recipe.Recipe.RecipeId;
import cr.chromapie.neikit.preparation.Preparation;
import cr.chromapie.neikit.preparation.PreparationClient;

final class CraftingPlanTracker {
    private List<BookmarkItem> chain = Collections.emptyList();
    private List<Integer> positions = Collections.emptyList();
    private Set<RecipeId> collapsed = Collections.emptySet();
    private PlanSolver solver;
    private Plan calculated;
    private ItemStack[] slots;
    private ItemStackAmount inventory;
    private ItemStackAmount staged;
    private long preparationVersion;
    private String language;
    private RecipeId extracted;
    private String loggedPlan;

    boolean isComplete() {
        return calculated == Plan.COMPLETE;
    }

    Plan current() {
        return calculated == null ? Plan.NO_TREE : calculated;
    }

    void invalidatePlan() {
        if (!isComplete()) calculated = null;
    }

    void clearTree() {
        solver = null;
        discardInventory();
        extracted = null;
        calculated = null;
        chain = Collections.emptyList();
        loggedPlan = null;
        positions = Collections.emptyList();
        collapsed = Collections.emptySet();
    }

    void discardInventory() {
        slots = null;
        inventory = null;
        staged = null;
    }

    void updateTree(Map<Integer, BookmarkItem> items, Set<RecipeId> collapsedRecipes) {
        boolean sameGroup = solver != null && chain.size() == items.size() && collapsed.equals(collapsedRecipes);
        if (sameGroup && sameChain(items, positions)) return;
        // Another group can shift all slot numbers without changing this group's definition.
        TreeMap<Integer, BookmarkItem> sorted = new TreeMap<>(items);
        positions = new ArrayList<>(sorted.keySet());
        if (sameGroup && sameChain(items, positions)) return;
        collapsed = new HashSet<>(collapsedRecipes);
        chain = new ArrayList<>(sorted.size());
        for (BookmarkItem item : sorted.values()) {
            BookmarkItem copy = item.copy();
            copy.itemStack = item.itemStack.copy();
            copy.permutations = new LinkedHashMap<>();
            item.permutations.forEach((key, stack) -> copy.permutations.put(key, stack.copy()));
            chain.add(copy);
        }
        solver = new PlanSolver(chain, collapsed);
        calculated = null;
    }

    boolean updateInventory(ItemStack[] backpack) {
        if (isComplete()) return false;
        int size = Backpack.size(backpack);
        boolean changed = slots == null || slots.length != size;
        if (changed) slots = new ItemStack[size];
        for (int i = 0; i < slots.length; i++) {
            ItemStack stack = backpack[i];
            if (!ItemStack.areItemStacksEqual(slots[i], stack)) {
                slots[i] = ItemStack.copyItemStack(stack);
                changed = true;
            }
        }
        boolean stockChanged = staged == null || Preparation.enabled && preparationVersion != PreparationClient.stockVersion();
        if (stockChanged) {
            ItemStackAmount stock = new ItemStackAmount();
            if (Preparation.enabled) {
                preparationVersion = PreparationClient.stockVersion();
                PreparationClient.addStock(stock);
            }
            stockChanged = !stock.equals(staged);
            staged = stock;
        }
        if (changed) {
            ItemStackAmount snapshot = Backpack.count(slots);
            changed = !snapshot.equals(inventory);
            inventory = snapshot;
        }
        RecipeId latest = Preparation.enabled ? PreparationClient.extractedRecipe(inventory) : null;
        boolean focusChanged = !Objects.equals(latest, extracted);
        extracted = latest;
        if (changed || stockChanged || focusChanged) calculated = null;
        return changed || stockChanged || focusChanged;
    }

    Plan refresh(String currentLanguage, boolean scheduled) {
        if (isComplete()) {
            return Plan.COMPLETE;
        }
        if (calculated == null || !currentLanguage.equals(language)) {
            language = currentLanguage;
            calculated = solver.calculate(inventory, staged, extracted);
            if (Diagnostics.detailed()) logPlan(calculated);
            if (extracted != null && !extracted.equals(calculated.preview)) {
                PreparationClient.clearExtractedRecipe();
                extracted = null;
            }
            if (isComplete()) {
                discardInventory();
            }
        }
        // The caller publishes inventory changes immediately and periodically refreshes the tree.
        return scheduled || isComplete() ? calculated : null;
    }

    private void logPlan(Plan plan) {
        Plan.Step step = plan.focusedStep();
        if (step == null) {
            for (Plan.Step candidate : plan.displaySteps) {
                if (candidate.recipeId != null) {
                    step = candidate;
                    break;
                }
            }
        }
        StringBuilder text = new StringBuilder("Tracker state=").append(plan.state)
                .append(" steps=").append(plan.displaySteps.size()).append(" focused=").append(plan.preview != null);
        if (step != null) {
            text.append(" machine=").append(step.handlerId).append(" output=").append(Diagnostics.item(step.recipeId.getResult()))
                    .append(" status=").append(step.status).append(" carried=").append(step.carriedCrafts)
                    .append('/').append(step.crafts);
            for (MachineReadiness.Demand input : step.machineDemands) {
                if (text.length() > 1900) break;
                if (input.originalFluid == null) text.append(" item=").append(Diagnostics.item(input.originalItem));
                else text.append(" fluid_mB=").append(input.originalFluid.getFluid().getName());
                text.append(" required=").append(input.requested).append(" staged=").append(input.staged)
                        .append(" missing=").append(input.shortfall);
            }
        }
        String summary = text.toString();
        if (!summary.equals(loggedPlan)) Diagnostics.detail(summary);
        loggedPlan = summary;
    }

    private boolean sameChain(Map<Integer, BookmarkItem> current, List<Integer> keys) {
        for (int i = 0; i < chain.size(); i++) {
            BookmarkItem previous = chain.get(i);
            BookmarkItem item = current.get(keys.get(i));
            if (item == null || !Objects.equals(previous.recipeId, item.recipeId) || previous.type != item.type
                    || previous.multiplier != item.multiplier || previous.factor != item.factor
                    || previous.chance != item.chance || previous.fluidCellAmount != item.fluidCellAmount
                    || !ItemStack.areItemStacksEqual(previous.itemStack, item.itemStack)
                    || !samePermutations(previous.permutations, item.permutations)) {
                return false;
            }
        }
        return true;
    }

    private static boolean samePermutations(Map<String, ItemStack> previous, Map<String, ItemStack> current) {
        if (previous.size() != current.size()) {
            return false;
        }
        for (Map.Entry<String, ItemStack> entry : previous.entrySet()) {
            if (!ItemStack.areItemStacksEqual(entry.getValue(), current.get(entry.getKey()))) {
                return false;
            }
        }
        return true;
    }
}
