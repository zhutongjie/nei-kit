package cr.chromapie.neikit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumChatFormatting;

import codechicken.nei.bookmark.BookmarkItem;
import codechicken.nei.recipe.Recipe.RecipeId;
import codechicken.nei.recipe.StackInfo;

public final class Plan {
    public static int recipeColor(RecipeId recipe) {
        // Adjacent metadata values should not paint the whole machine batch the same color.
        int seed = ChainRecipe.colorSeed(recipe);
        float hue = (seed * 0x9E3779B9 >>> 16) / 65536F;
        return java.awt.Color.HSBtoRGB(hue, 0.65F, 1F);
    }

    enum State {
        NO_TREE, SNAPSHOT_OFF, EMPTY, ACTIVE, COMPLETE
    }

    enum Status {
        GATHER, READY, STAGED, WAITING;

        boolean ready() {
            return this == READY || this == STAGED;
        }
    }

    static final Plan NO_TREE = new Plan(State.NO_TREE);
    static final Plan SNAPSHOT_OFF = new Plan(State.SNAPSHOT_OFF);
    static final Plan EMPTY = new Plan(State.EMPTY);
    static final Plan COMPLETE = new Plan(State.COMPLETE);

    final State state;
    final boolean workbenchReady;
    final transient List<Step> steps;
    @com.google.gson.annotations.SerializedName("steps")
    final List<Step> displaySteps;
    final List<Step> blocked;
    final transient RecipeId preview;
    final transient List<Step> focusedBatch;

    private Plan(State state) {
        this(state, Collections.emptyList(), Collections.emptyList(), false, Collections.emptyList(), null, Collections.emptyList());
    }

    Plan(List<Step> steps, List<Step> blocked, boolean workbenchReady, List<Step> displaySteps,
            RecipeId preview, List<Step> focusedBatch) {
        this(State.ACTIVE, steps, blocked, workbenchReady, displaySteps, preview, focusedBatch);
    }

    private Plan(State state, List<Step> steps, List<Step> blocked, boolean workbenchReady, List<Step> displaySteps,
            RecipeId preview, List<Step> focusedBatch) {
        this.preview = preview;
        this.focusedBatch = Collections.unmodifiableList(focusedBatch);
        this.state = state;
        this.workbenchReady = workbenchReady;
        this.steps = Collections.unmodifiableList(steps);
        this.displaySteps = Collections.unmodifiableList(displaySteps);
        this.blocked = Collections.unmodifiableList(blocked);
    }

    boolean canPreview() {
        return focusedStep() != null && focusedStep().carriedCrafts > 0;
    }

    Step focusedStep() {
        return preview == null || displaySteps.isEmpty() ? null : displaySteps.get(0);
    }

    static final class Step {
        long carriedCrafts;

        boolean partial() {
            return carriedCrafts > 0 && carriedCrafts < crafts;
        }

        String roundLabel() {
            return partial() ? carriedCrafts + "/" + crafts : Long.toString(crafts);
        }
        String machineLabel() {
            return circuitSuffix.isEmpty() ? handler : circuitSuffix + " " + handler;
        }

        boolean compatible(Step other) {
            return recipeId != null && other.recipeId != null
                    && MaterialChain.sameSetup(recipeId, ingredients, other.recipeId, other.ingredients);
        }

        transient List<BookmarkItem> ingredients = Collections.emptyList();
        transient RecipeId recipeId;
        transient ItemStack missingInput;
        transient long missingAmount;
        transient double matchScore;
        final Status status;
        final long crafts;
        final transient String handlerId;
        final String handler;
        final String circuitSuffix;
        final transient List<ItemStack> circuits;
        final transient List<ItemStack> reusable;
        private final transient List<ItemStack> inputIcons;
        final transient List<MachineReadiness.Demand> machineDemands;
        final transient List<MachineReadiness.OrderedInput> orderedInputs;
        final transient List<List<ItemStack>> sortInputs;
        final transient int recipeColor;
        final List<Product> items;

        Step(Product item) {
            this(Status.GATHER, 0, null, "", Collections.emptyList(), Collections.emptyList(),
                    Collections.singletonList(item), Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), 0);
        }

        Step(Status status, long crafts, String handlerId, String handler, List<ItemStack> circuits,
                List<ItemStack> reusableItems, List<Product> items,
                List<MachineReadiness.Demand> machineDemands, List<MachineReadiness.OrderedInput> orderedInputs,
                List<List<ItemStack>> sortInputs, int recipeColor) {
            this.status = status;
            this.crafts = crafts;
            this.handlerId = handlerId;
            this.handler = handler;
            this.circuits = Collections.unmodifiableList(circuits);
            this.reusable = Collections.unmodifiableList(reusableItems);
            if (reusableItems.isEmpty()) {
                inputIcons = this.circuits;
            } else {
                List<ItemStack> icons = new ArrayList<>(circuits);
                icons.addAll(reusableItems);
                inputIcons = Collections.unmodifiableList(icons);
            }
            this.circuitSuffix = circuits.isEmpty() ? "" : circuits.stream()
                    .map(stack -> Integer.toString(stack.getItemDamage()))
                    .collect(Collectors.joining(", ", "[", "]"));
            this.items = Collections.unmodifiableList(items);
            this.machineDemands = Collections.unmodifiableList(machineDemands);
            this.orderedInputs = Collections.unmodifiableList(orderedInputs);
            this.sortInputs = sortInputs;
            this.recipeColor = recipeColor;
        }

        Step(Status status, long crafts, String handlerId, String handler, List<ItemStack> circuits,
                List<ItemStack> reusableItems, List<Product> items, List<MachineReadiness.Demand> machineDemands,
                List<MachineReadiness.OrderedInput> orderedInputs) {
            this(status, crafts, handlerId, handler, circuits, reusableItems, items, machineDemands, orderedInputs,
                    Collections.emptyList(), 0);
        }

        boolean recommends(ItemStack candidate, boolean circuit) {
            if (candidate == null) return false;
            for (ItemStack setting : circuit ? circuits : reusable) {
                if (circuit ? setting.isItemEqual(candidate) : StackInfo.equalItemAndNBT(setting, candidate, true)) return true;
            }
            return false;
        }

        List<ItemStack> inputIcons() {
            return Settings.showReusableItems ? inputIcons : circuits;
        }
    }

    static final class Product {
        final String name;
        final long amount;
        final boolean fluid;
        final boolean approximate;
        final transient ItemStack icon;

        Product(ItemStack stack, long amount, boolean approximate) {
            this.name = EnumChatFormatting.getTextWithoutFormattingCodes(stack.getDisplayName());
            this.amount = amount;
            this.fluid = StackInfo.isFluidDisplayItem(stack);
            this.approximate = approximate;
            this.icon = stack;
        }
    }
}
