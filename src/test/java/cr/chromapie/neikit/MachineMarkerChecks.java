package cr.chromapie.neikit;

import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.io.File;
import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import net.minecraft.client.resources.LanguageManager;
import net.minecraft.client.resources.Locale;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.launchwrapper.IClassTransformer;
import net.minecraft.launchwrapper.Launch;
import net.minecraft.launchwrapper.LaunchClassLoader;
import net.minecraft.world.ChunkPosition;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.ItemFluidContainer;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Opcodes;

import codechicken.nei.ItemStackAmount;
import codechicken.nei.PositionedStack;
import codechicken.nei.bookmark.BookmarkItem;
import codechicken.nei.bookmark.BookmarkItem.BookmarkItemType;
import codechicken.nei.config.ConfigSet;
import codechicken.nei.item.ItemFluidDisplay;
import codechicken.nei.recipe.Recipe.RecipeId;
import codechicken.nei.recipe.StackInfo;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.network.internal.FMLProxyPacket;
import cpw.mods.fml.relauncher.FMLInjectionData;
import cpw.mods.fml.relauncher.ReflectionHelper;
import cr.chromapie.neikit.preparation.PreparationLayoutChecks;
import io.netty.buffer.ByteBuf;

public final class MachineMarkerChecks {
    private static final ChunkPosition LEFT = new ChunkPosition(4, 64, -7);
    private static final ChunkPosition RIGHT = new ChunkPosition(8, 64, -7);
    private static Fluid A;
    private static Fluid B;
    private static int checks;

    private MachineMarkerChecks() {}

    public static void main(String[] args) throws ReflectiveOperationException, IOException {
        if (MachineMarkerChecks.class.getClassLoader() != Launch.classLoader) {
            URLClassLoader app = (URLClassLoader) MachineMarkerChecks.class.getClassLoader();
            Launch.classLoader = new LaunchClassLoader(app.getURLs());
            Launch.classLoader.registerTransformer(NeiTestAccess.class.getName());
            Launch.blackboard = new HashMap<>();
            Thread.currentThread().setContextClassLoader(Launch.classLoader);
            Launch.classLoader.loadClass(MachineMarkerChecks.class.getName()).getMethod("main", String[].class)
                    .invoke(null, (Object) args);
            return;
        }
        Loader.injectData("7", "10", "99", "99", "1.7.10", "9.05", new File("."), Collections.emptyList());
        Bootstrap.func_151354_b();
        A = fluid("neikit_check_a");
        B = fluid("neikit_check_b");
        check(MachineReadiness.evaluate(step(demand(1000, 600, A)), machine(port(LEFT, -1, false, stock(A, 600))))
                .status == Plan.Status.READY, "Machine stock covers the shortage after player inventory");
        check(MachineReadiness.evaluate(step(demand(1000, 600, A)), machine(port(LEFT, -1, false, stock(A, 599))))
                .status == Plan.Status.WAITING, "Partially covered shortages remain waiting");
        check(MachineReadiness.evaluate(step(demand(400, 400, A, B), demand(400, 400, A)),
                machine(port(LEFT, -1, false, stock(A, 400)), port(RIGHT, -1, false, stock(B, 400))))
                .status == Plan.Status.READY, "The flexible ingredient can yield the only matching fluid to another ingredient");
        check(MachineReadiness.evaluate(step(demand(400, 400, A), demand(400, 400, A)),
                machine(port(LEFT, -1, false, stock(A, 400))))
                .status == Plan.Status.WAITING, "The same physical stock is counted once per craft");
        check(MachineReadiness.evaluate(step(demand(400, 400, A), demand(400, 400, B)),
                machine(port(LEFT, 1, false, stock(A, 400)), port(RIGHT, 2, false, stock(B, 400))))
                .status == Plan.Status.WAITING, "Separated hatch colors cannot pool stock");
        check(MachineReadiness.evaluate(step(demand(600, 600, A)),
                machine(port(LEFT, -1, true, stock(A, 400)), port(RIGHT, -1, true, stock(A, 400))))
                .status == Plan.Status.WAITING, "Two ME views of a resource cannot double the amount");
        check(MachineReadiness.evaluate(step(demand(400, 400, A), demand(400, 400, B)),
                machine(port(LEFT, -1, false), port(RIGHT, -1, false))).routes.size() == 2,
                "Two distinct fluids are sent to different single-tank hatches");
        check(MachineReadiness.evaluate(step(demand(400, 400, A)),
                machine(port(LEFT, -1, false, stock(B, 400)), port(RIGHT, -1, false))).routes.containsKey(RIGHT),
                "A hatch occupied by a different fluid is skipped");
        check(MachineReadiness.evaluate(step(demand(1000, 600, A)),
                new MachineSnapshot(false, false, Collections.emptyList(), Collections.emptyList()))
                .status == Plan.Status.WAITING, "An unformed structure remains waiting");

        MachineShape shape = new MachineShape(LEFT, Arrays.asList(LEFT, RIGHT));
        check(shape.x == 6.5, "Structure label is centered between the physical members");
        check(shape.inRange(8.9, 64.5, -6.5, 0.01), "A structure is in range from a far extremity");
        check(!shape.inRange(6.5, 64.5, -6.5, 0.01), "The interior gap does not count as a structure block");
        checkOrderedInputs();
        checkCombinedInputs();
        checkInputFocus();
        checkPacket();
        checkSilhouettes();
        checkCraftingCompletion();
        if (Boolean.parseBoolean(System.getenv("NEIKIT_BENCHMARK"))) {
            RecipeBenchmark.run(translationsForTests());
        }
        checkCraftableMaterialPull();
        checkPreparationTreeOrder();
        checkRecipeBatches();
        check(WholeRounds.best(Long.MAX_VALUE, n -> n <= 140 ? n : null) == 140,
                "Round selection terminates at the long limit");
        check(WholeRounds.best(9, n -> null) == null, "No feasible whole round returns no reservation");
        RecipeMatrixChecks.run(translationsForTests());
        checkKilnSorting();
        checkMachineBatches();
        checkSteamManufacturer();
        checkPreviewFrames();
        checkInventoryOrder();
        checkFluidPull();
        checkProcessing();
        checkChainSnapshots();
        checkBackgroundRefresh();
        checkStagedReadiness();
        checkInventoryDisplay();
        checkQuantityMatch();
        checkTrackerPriority();
        checkExtractedRecipe();
        checkInputHints();
        checkFavorites();
        checkRecipeTabs();
        checkDiagnostics();
        checkSetupSuggestions();
        checkCoverTools();
        checkInputIcons();
        System.out.println(checks + " crafting tracker and machine marker checks passed");
        PreparationLayoutChecks.run();
    }

    public static final class NeiTestAccess implements IClassTransformer {
        @Override
        public byte[] transform(String name, String transformedName, byte[] bytes) {
            String field;
            if ("net.minecraft.nbt.NBTTagCompound".equals(name)) {
                field = "tagMap";
            } else if ("net.minecraft.nbt.NBTTagList".equals(name)) {
                field = "tagList";
            } else {
                return bytes;
            }
            // Apply NEI's NBT access rules in this standalone test.
            ClassWriter writer = new ClassWriter(0);
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM5, writer) {
                @Override
                public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                    if (field.equals(name)) {
                        access = (access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED)) | Opcodes.ACC_PUBLIC;
                    }
                    return super.visitField(access, name, descriptor, signature, value);
                }
            }, 0);
            return writer.toByteArray();
        }
    }

    private static void checkCraftingCompletion() {
        new LanguageManager(null, "en_US");
        Locale locale = ReflectionHelper.getPrivateValue(LanguageManager.class, null, "currentLocale");
        Map<String, String> translations = ReflectionHelper.getPrivateValue(Locale.class, locale, "field_135032_a");
        translations.put("item.iron_ingot.name", "Iron Ingot");
        translations.put("gt.recipe.macerator", "Macerator");
        translations.put("gtnl.recipe.primitive_brick_kiln", "Primitive brick kiln");
        translations.put("gtnl.recipe.steam_manufacturer", "Steam manufacturer");
        translations.put("item.gold_ingot.name", "Gold Ingot");
        ItemStack result = new ItemStack(Items.iron_ingot);
        ItemStack ingredient = new ItemStack(Items.gold_ingot);
        RecipeId recipe = RecipeId.of(result, "item.iron_ingot.name", Collections.singletonList(ingredient));
        BookmarkItem output = BookmarkItem.builder(0, result).recipeId(recipe).type(BookmarkItemType.RESULT)
                .factor(1).multiplier(2).build();
        BookmarkItem input = BookmarkItem.builder(0, ingredient).recipeId(recipe).type(BookmarkItemType.INGREDIENT)
                .factor(1).permutations(BookmarkItem.Builder.generatePermutations(ingredient)).build();
        Map<Integer, BookmarkItem> tree = new HashMap<>();
        tree.put(10, input);
        tree.put(11, output);
        ItemStack[] inventory = new ItemStack[37];
        inventory[36] = new ItemStack(Items.iron_ingot, 2);
        CraftingPlanTracker tracker = new CraftingPlanTracker();
        tracker.updateTree(tree, Collections.emptySet());
        tracker.updateInventory(inventory);
        check(tracker.refresh("en_US", true).state == Plan.State.ACTIVE, "A new tree with missing targets starts active");

        inventory[36] = null;
        check(!tracker.updateInventory(inventory), "Offhand contents cannot complete an order or change its focus");
        ItemStack acquired = result.copy();
        inventory[0] = acquired;
        check(tracker.updateInventory(inventory) && tracker.refresh("en_US", false) == null && !tracker.isComplete(),
                "Partial output does not clear the overlays or bypass the regular plan refresh");
        acquired.stackSize = 2;
        check(tracker.updateInventory(inventory) && tracker.refresh("en_US", false) == Plan.COMPLETE,
                "An in-place stack increase completes the full order before the scheduled refresh");

        inventory[0] = null;
        check(!tracker.updateInventory(inventory), "A completed session no longer reads or recalculates inventory");
        tracker.discardInventory();
        check(tracker.refresh("zh_CN", true) == Plan.COMPLETE,
                "Removing the output, disabling the snapshot, and changing language preserve completion");

        Map<Integer, BookmarkItem> reindexed = new HashMap<>();
        reindexed.put(23, input.copy());
        reindexed.put(24, output.copy());
        tracker.updateTree(reindexed, Collections.emptySet());
        check(tracker.isComplete(), "Moving another bookmark group leaves the active tree completed");

        output.multiplier = 3;
        tracker.updateTree(tree, Collections.emptySet());
        tracker.updateInventory(inventory);
        check(tracker.refresh("en_US", true).state == Plan.State.ACTIVE,
                "Editing the target quantity starts tracking from the current empty inventory");
        ItemStack remaining = result.copy();
        remaining.stackSize = 3;
        inventory[0] = remaining;
        tracker.updateInventory(inventory);
        check(tracker.refresh("en_US", false) == Plan.COMPLETE, "The edited quantity can complete again");

        input.itemStack.setStackDisplayName("Edited ingredient");
        tracker.updateTree(tree, Collections.emptySet());
        check(!tracker.isComplete(), "In-place changes to an ingredient's NBT reset completion");

        inventory[0] = null;
        CraftingPlanTracker reopened = new CraftingPlanTracker();
        reopened.updateTree(tree, Collections.emptySet());
        reopened.updateInventory(inventory);
        check(reopened.refresh("en_US", true).state == Plan.State.ACTIVE,
                "Reopening the same tree starts a new session after the output was consumed");
    }

    private static void checkChainSnapshots() {
        List<BookmarkItem> items = new ArrayList<>();
        String machine = "gt.recipe.wiremill";
        for (int i = 0; i < 12; i++) {
            ItemStack input = new ItemStack(Items.dye, 1 + i % 3, i % 4);
            if (i >= 8) input.setStackDisplayName("tagged " + i);
            addPullRecipe(items, machine, new ItemStack(Items.diamond), 1 + i, input);
        }
        for (int amount : new int[] { 250, 750 }) {
            addPullRecipe(items, "mixer", new ItemStack(Items.gold_ingot), 2,
                    ItemFluidDisplay.createStack(FluidRegistry.WATER, amount));
        }
        addPullRecipe(items, "mixer", new ItemStack(Items.gold_ingot), 2,
                ItemFluidDisplay.createStack(FluidRegistry.LAVA, 250));
        List<BookmarkItem> snapshot = ChainRecipe.snapshot(items);
        for (int i = 0; i < items.size(); i++) {
            BookmarkItem raw = items.get(i), indexed = snapshot.get(i);
            check(raw != indexed && raw.recipeId != indexed.recipeId && raw.equals(indexed) && indexed.equals(raw)
                    && raw.hashCode() == indexed.hashCode() && raw.recipeId.hashCode() == indexed.recipeId.hashCode()
                    && raw.recipeId.toJsonObject().equals(indexed.recipeId.toJsonObject()),
                    "Ordinary NEI bookmarks and local snapshots are interchangeable");
            check(Plan.recipeColor(raw.recipeId) == Plan.recipeColor(indexed.recipeId),
                    "Staging, backpack and machine share the same color");
            for (int j = 0; j < items.size(); j++) {
                check(raw.equals(items.get(j)) == indexed.equals(snapshot.get(j))
                        && raw.recipeId.equals(items.get(j).recipeId) == indexed.recipeId.equals(snapshot.get(j).recipeId),
                        "Snapshot comparisons preserve NEI metadata, NBT, quantity and fluid rules");
            }
        }
        check(Plan.recipeColor(items.get(0).recipeId) != Plan.recipeColor(items.get(2).recipeId),
                "Different materials on the same machine are distinguishable");
    }

    private static void checkBackgroundRefresh() {
        ItemStack[] slots = new ItemStack[36];
        slots[9] = new ItemStack(Items.iron_ingot, 4);
        slots[10] = slots[9].copy();
        List<BookmarkItem> tree = new ArrayList<>();
        addPullRecipe(tree, "gt.recipe.macerator", new ItemStack(Items.gold_ingot), 1, slots[9].copy());
        addPullRecipe(tree, "gt.recipe.macerator", new ItemStack(Items.diamond), 1, new ItemStack(Items.coal));
        Plan plan = new PlanSolver(tree, Collections.emptySet()).calculate(
                ItemStackAmount.of(Arrays.asList(slots)), new ItemStackAmount());
        InputHints.Backgrounds colors = new InputHints.Backgrounds();
        colors.refresh(slots, plan);
        ItemStack original = slots[9];
        List<Integer> first = colors.colors(original, 0);
        colors.refresh(slots, plan);
        check(!first.isEmpty() && first == colors.colors(original, 0) && colors.colors(slots[10], 0).isEmpty(),
                "Unchanged stacks reuse tints");
        slots[9] = original.copy();
        colors.refresh(slots, plan);
        check(colors.colors(original, 0).isEmpty() && !colors.colors(slots[9], 0).isEmpty(),
                "Equal server replacement gets its own highlight");
        slots[9].stackSize = 2;
        colors.refresh(slots, plan);
        check(!colors.colors(slots[10], 0).isEmpty(), "In-place count changes rebuild the allocation");
        slots[9].setStackDisplayName("new NBT");
        colors.refresh(slots, plan);
        check(colors.colors(slots[9], 0).isEmpty() && !colors.colors(slots[10], 0).isEmpty(),
                "In-place NBT changes clear stale highlights");
        colors.refresh(slots, Plan.NO_TREE);
        check(colors.colors(slots[10], 0).isEmpty(), "Switching plans clears the previous highlights");
        colors.refresh(slots, plan);
        colors.clear();
        check(colors.colors(slots[10], 0).isEmpty(), "Closing inventory drops its references");
    }

    private static void checkInventoryOrder() {
        ItemStack[] inventory = new ItemStack[37];
        inventory[0] = new ItemStack(Items.iron_ingot);
        inventory[9] = new ItemStack(Items.coal);
        inventory[11] = new ItemStack(Items.gold_ingot);
        inventory[12] = new ItemStack(Items.iron_ingot);
        Plan.Step recipe = new Plan.Step(Plan.Status.READY, 1, "press", "", Collections.emptyList(),
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                Arrays.asList(Collections.singletonList(inventory[12]), Collections.singletonList(inventory[11])), 0);
        List<Integer> order = InputHints.order(inventory, Collections.singletonList(recipe), new int[27]);
        check(order.size() == 27 && order.subList(0, 4).equals(Arrays.asList(3, 2, 0, 1)),
                "Recipe inputs precede unrelated stacks and empty slots in the backpack");
        inventory[12] = new ItemStack(Items.iron_ingot, 10);
        int[] counts = new int[27];
        order = InputHints.order(inventory, Collections.singletonList(recipe), counts);
        check(order.size() == 27 && order.subList(0, 4).equals(Arrays.asList(3, 2, 3, 0))
                && counts[0] == 1 && counts[2] == 9, "One craft uses one ingot and leaves nine behind");
        Settings.splitStacks = false;
        InputHints.order(inventory, Collections.singletonList(recipe), counts);
        check(counts[0] == 10, "Disabling splits leaves complete stacks in recipe order");
        Settings.splitStacks = true;
        inventory[11] = new ItemStack(Items.gold_ingot, 2);
        order = InputHints.order(inventory, Arrays.asList(recipe, recipe), new int[27]);
        check(order.subList(0, 6).equals(Arrays.asList(3, 2, 3, 2, 3, 0)),
                "Each recipe receives a distinct group before the remainder");
        for (int i = 9; i < 36; i++) if (inventory[i] == null) inventory[i] = new ItemStack(Items.apple);
        order = InputHints.order(inventory, Collections.singletonList(recipe), counts);
        check(order.size() == 27 && counts[0] == 10 && counts[1] == 2,
                "A full backpack keeps whole stacks when there is no space to split");
    }

    private static Map<String, String> translationsForTests() {
        Locale locale = ReflectionHelper.getPrivateValue(LanguageManager.class, null, "currentLocale");
        return ReflectionHelper.getPrivateValue(Locale.class, locale, "field_135032_a");
    }

    private static void checkKilnSorting() {
        List<BookmarkItem> tree = new ArrayList<>();
        String kiln = "gtnl.recipe.primitive_brick_kiln";
        addPullRecipe(tree, kiln, new ItemStack(Items.diamond, 16), 1,
                new ItemStack(Items.dye, 8, 1), new ItemStack(Items.dye, 8, 2), new ItemStack(Items.dye, 8, 3));
        addPullRecipe(tree, kiln, new ItemStack(Items.stick), 1, new ItemStack(Items.emerald));
        addPullRecipe(tree, kiln, new ItemStack(Items.paper), 1, new ItemStack(Items.dye, 16, 1));
        PlanSolver solver = new PlanSolver(tree, Collections.emptySet());
        ItemStack[] inventory = new ItemStack[36];
        inventory[9] = new ItemStack(Items.dye, 24, 1);
        inventory[10] = new ItemStack(Items.dye, 8, 2);
        inventory[11] = new ItemStack(Items.dye, 8, 3);
        for (int i = 12; i < 29; i++) inventory[i] = new ItemStack(Items.apple);
        Plan plan = solver.calculate(ItemStackAmount.of(Arrays.asList(inventory)), new ItemStackAmount());
        int[] counts = new int[27];
        List<Integer> order = InputHints.order(inventory, plan.focusedBatch, counts);
        check(PreparationLayoutChecks.sortBackpack(inventory, order, counts), "Server accepts the kiln split");
        check(inventory[9].stackSize == 8 && inventory[10].stackSize == 8 && inventory[11].stackSize == 8
                && inventory[12].stackSize == 16 && inventory[12].getItemDamage() == 1,
                "Kiln sorts 24+8+8 into 8+8+8 followed by 16 surplus");
        InputHints.Backgrounds colors = new InputHints.Backgrounds();
        int[] again = new int[27];
        List<Integer> repeat = InputHints.order(inventory, plan.focusedBatch, again, null, colors);
        check(!colors.colors(inventory[9], 0).isEmpty() && !colors.colors(inventory[10], 0).isEmpty()
                && !colors.colors(inventory[11], 0).isEmpty() && colors.colors(inventory[12], 0).isEmpty(),
                "Only three kiln stacks receive background and border");
        check(PreparationLayoutChecks.sortBackpack(inventory, repeat, again) && inventory[12].stackSize == 16
                && inventory[9].stackSize == 8, "Repeating the kiln sort keeps the split stable");
        inventory[9] = new ItemStack(Items.apple);
        inventory[12] = new ItemStack(Items.dye, 24, 1);
        order = InputHints.order(inventory, plan.focusedBatch, counts);
        check(PreparationLayoutChecks.sortBackpack(inventory, order, counts)
                && inventory[9].getItemDamage() == 1 && inventory[10].getItemDamage() == 2
                && inventory[11].getItemDamage() == 3 && inventory[12].stackSize == 16
                && inventory[13].getItem() == Items.apple, "Kiln surplus follows the batch even from unsorted slots");
        Plan.Step other = plan.steps.stream().filter(step -> step.items.get(0).icon.getItem() == Items.paper)
                .findFirst().get();
        Map<ChunkPosition, List<Plan.Step>> controllers = new HashMap<>();
        controllers.put(RIGHT, Collections.singletonList(other));
        InputHints.scopeWindow(plan, controllers);
        check(controllers.get(RIGHT).contains(other), "An unrelated machine keeps its own input hints");
        controllers.put(LEFT, Arrays.asList(other, plan.focusedStep()));
        InputHints.scopeWindow(plan, controllers);
        check(controllers.size() == 1 && controllers.get(LEFT).equals(plan.focusedBatch),
                "A shared bus cannot reserve leftovers for a second controller");
        InputAllocation loading = new InputAllocation(Arrays.asList(Arrays.copyOfRange(inventory, 9, 13)), null);
        loading.allocate(machine(orderedPort(LEFT, MachineSnapshot.ITEM, 0, Collections.emptyList(), Collections.emptyList())),
                LEFT, controllers.get(LEFT));
        check(loading.hints.size() == 3 && !loading.hints.containsKey(inventory[12]),
                "The kiln's other recipe cannot light up the spare sixteen");
        colors.refresh(loading.hints);
        List<Integer> machineColors = colors.colors(inventory[9], 0);
        colors.refresh(loading.hints);
        check(!machineColors.isEmpty() && machineColors == colors.colors(inventory[9], 0)
                && colors.colors(inventory[12], 0).isEmpty(), "A stable machine allocation reuses only assigned tints");
        colors.refresh(Collections.emptyMap());
        check(colors.colors(inventory[9], 0).isEmpty(), "An empty machine allocation clears old slot colors");
        Map<Integer, List<InputAllocation.Hint>> loads = new HashMap<>();
        for (int i = 0; i < 3; i++) loads.put(i, loading.hints.get(inventory[9 + i]));
        order = InputHints.order(inventory, controllers.get(LEFT), counts, loads, null);
        check(PreparationLayoutChecks.sortBackpack(inventory, order, counts) && inventory[12].stackSize == 16
                && counts[0] == 8 && counts[1] == 8 && counts[2] == 8, "Machine sorting preserves the same three portions");
    }

    private static void checkPreviewFrames() {
        check(HudOverlay.wrapMachine(90, 34, 60, 1) && !HudOverlay.wrapMachine(180, 34, 60, 1)
                && !HudOverlay.wrapMachine(40, 40, 0, 0), "A long machine label gets a dedicated line only when needed");
        check("×2/25".equals(HudOverlay.rounds(2, 25)) && "×7".equals(HudOverlay.rounds(7, 7)),
                "The tracker and the animation use the same partial and complete round labels");
        check(RecipeAnimation.Frame.fit(0, 140, 170, 300) == null
                && RecipeAnimation.Frame.fit(166, 150, 120, 16) == null
                && RecipeAnimation.Frame.fit(166, 150, -1, 160) == null,
                "No drawable or legible preview leaves the bookmark panel intact");
        for (int width : new int[] {72, 100, 120, 176, 220, 320, 500}) {
            for (int screen : new int[] {160, 240, 360, 480, 1080}) {
                for (int font : new int[] {8, 9, 12, 14}) {
                    int title = MachineRecipePanel.headerHeight(font);
                    int available = screen - title - 1;
                    for (int height : new int[] {54, 83, 160, 320, 640}) {
                        RecipeAnimation.Frame frame = RecipeAnimation.Frame.fit(166, height, width - 10, available);
                        if (frame == null) {
                            check(available * 3 < height || (width - 10) * 3 < 166, "Compact mode only for tiny previews");
                            continue;
                        }
                        check(frame.width <= width - 10 && frame.height + title + 1 <= screen
                                && frame.scale <= 1, "The full recipe and both lines of the machine panel fit on screen");
                        int x = (width - frame.width) / 2;
                        int y = title + 10;
                        check(frame.contains(x, y, x, y) && !frame.contains(x, y, x, y - 1)
                                && !frame.contains(x, y, x + frame.width, y)
                                && !frame.contains(x, y, x, y + frame.height), "Title and margins never hit an ingredient");
                        int rx = x + Math.round(27 * frame.scale);
                        int ry = y + Math.round(27 * frame.scale);
                        check(Math.abs(frame.local(rx, x) - 27) <= 2 && Math.abs(frame.local(ry, y) - 27) <= 2,
                                "Scaled slot centers resolve to the same input on all supported font heights");
                    }
                }
            }
        }
    }

    private static void checkSteamManufacturer() {
        String steam = "gtnl.recipe.steam_manufacturer";
        RecipeMachines machines = new RecipeMachines();
        Set<String> maps = new java.util.HashSet<>(Arrays.asList(steam, "gt.recipe.assembler"));
        check(machines.matchesWindow(steam, maps, null, null)
                && machines.matchesWindow("gt.recipe.assembler", maps, null, null)
                && !machines.matchesWindow("gt.recipe.macerator", maps, null, null),
                "An add-on controller can expose both recipe maps without an NEI catalyst");
        List<BookmarkItem> tree = new ArrayList<>();
        ItemStack circuit = new ItemStack(Items.dye, 0, 24);
        addPullRecipe(tree, steam, new ItemStack(Items.paper), 25, new ItemStack(Items.iron_ingot, 4), circuit);
        addPullRecipe(tree, steam, new ItemStack(Items.stick), 1, new ItemStack(Items.gold_ingot), circuit);
        ItemStack stack = new ItemStack(Items.iron_ingot, 10);
        Plan plan = new PlanSolver(tree, Collections.emptySet()).calculate(
                ItemStackAmount.of(Collections.singletonList(stack)), new ItemStackAmount());
        check(plan.canPreview() && "2/25".equals(plan.focusedStep().roundLabel())
                && "partial".equals(HudOverlay.statusKey(plan.focusedStep())),
                "The steam manufacturer reports two available crafts and a virtual circuit");
        MachineSnapshot.Port bus = orderedPort(LEFT, MachineSnapshot.ITEM, 0, Collections.emptyList(), Collections.emptyList());
        InputAllocation loading = new InputAllocation(Collections.singletonList(stack), null);
        loading.allocate(machine(bus), LEFT, plan.focusedBatch);
        check(loading.hints.get(stack).get(0).amount == 8, "A steam bus marks only eight of ten items for two crafts");
        InputAllocation toppedUp = new InputAllocation(Collections.singletonList(stack), null);
        toppedUp.allocate(machine(bus).withOpenItems(LEFT, Collections.singletonList(new ItemStack(Items.iron_ingot, 3))),
                LEFT, plan.focusedBatch);
        check(toppedUp.steps().equals(plan.focusedBatch) && toppedUp.rounds(plan.focusedStep()) == 3
                && loading.rounds(plan.focusedStep()) == 2, "The machine panel counts already loaded items");
        InputAllocation onlyLoaded = new InputAllocation(Collections.emptyList(), null);
        onlyLoaded.allocate(machine(bus).withOpenItems(LEFT, Collections.singletonList(new ItemStack(Items.iron_ingot, 8))),
                LEFT, plan.focusedBatch, true);
        check(onlyLoaded.hints.isEmpty() && onlyLoaded.rounds(plan.focusedStep()) == 2,
                "Loaded materials keep the animation visible without asking for more items");
        check(toppedUp.hints.get(stack).get(0).amount == 9,
                "Three items already in the steam bus allow three rounds with nine more");
    }

    private static void checkMachineBatches() {
        String bender = "gt.recipe.metalbender";
        String wiremill = "gt.recipe.wiremill";
        List<BookmarkItem> chain = new ArrayList<>();
        ItemStack[] inventory = new ItemStack[36];
        ItemStack iron = new ItemStack(Items.iron_ingot), gold = new ItemStack(Items.gold_ingot);
        ItemStack setting = new ItemStack(Items.dye, 0, 1);
        addPullRecipe(chain, bender, new ItemStack(Items.stick), 3, iron, setting);
        addPullRecipe(chain, bender, new ItemStack(Items.diamond), 4, gold, setting);
        addPullRecipe(chain, bender, new ItemStack(Items.paper), 2, new ItemStack(Items.coal), new ItemStack(Items.dye, 0, 2));
        addPullRecipe(chain, wiremill, new ItemStack(Items.redstone), 2, new ItemStack(Items.emerald), setting);
        ItemStackAmount stock = ItemStackAmount.of(Arrays.asList(new ItemStack(Items.iron_ingot, 10),
                new ItemStack(Items.gold_ingot, 10), new ItemStack(Items.coal, 10), new ItemStack(Items.emerald, 10)));
        ItemStackAmount result = CraftableMaterialPull.selectRecipe(new MaterialChain(chain, Collections.emptySet()),
                new ItemStackAmount(), stock, MachineFluids.EMPTY, null, inventory);
        check(result.size() == 2 && result.getOrDefault(iron, 0) == 3 && result.getOrDefault(gold, 0) == 4,
                "One bender pull includes both circuit 1 products, excluding circuit 2 and wiremill");
        Settings.batchMachines = false;
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(chain, Collections.emptySet()),
                new ItemStackAmount(), stock, MachineFluids.EMPTY, bender, inventory);
        check(result.size() == 1, "Disabling machine batching limits the transfer to a single recipe");
        Settings.batchMachines = true;
        Arrays.fill(inventory, new ItemStack(Items.apple, 64));
        inventory[9] = null;
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(chain, Collections.emptySet()),
                ItemStackAmount.of(Arrays.asList(inventory)), stock, MachineFluids.EMPTY, bender, inventory);
        check(result.size() == 1, "Compatible recipes share the last free slot");
        Arrays.fill(inventory, null);
        inventory[9] = new ItemStack(Items.gold_ingot, 2);
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(chain, Collections.emptySet()),
                ItemStackAmount.of(Arrays.asList(inventory)), stock, MachineFluids.EMPTY, bender, inventory);
        check(result.size() == 2 && result.getOrDefault(iron, 0) == 3 && result.getOrDefault(gold, 0) == 2,
                "Batch pull credits carried materials before taking the remainder");
        Arrays.fill(inventory, null);
        chain.clear();
        addPullRecipe(chain, "gt.recipe.macerator", new ItemStack(Items.stick), 3, iron);
        addPullRecipe(chain, "gt.recipe.macerator", new ItemStack(Items.diamond), 4, gold);
        addPullRecipe(chain, "gt.recipe.macerator", new ItemStack(Items.paper), 2,
                new ItemStack(Items.coal), new ItemStack(Items.dye, 0, 0));
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(chain, Collections.emptySet()),
                new ItemStackAmount(), stock, MachineFluids.EMPTY, null, inventory);
        check(result.size() == 2 && result.getOrDefault(iron, 0) == 3 && result.getOrDefault(gold, 0) == 4,
                "Circuit-free grinding stays separate from circuit setting zero");
        ItemStackAmount carried = ItemStackAmount.of(Arrays.asList(new ItemStack(Items.iron_ingot, 3),
                new ItemStack(Items.gold_ingot, 4)));
        Plan plan = new PlanSolver(chain, Collections.emptySet()).calculate(carried, new ItemStackAmount());
        check(plan.focusedBatch.size() == 2 && plan.focusedBatch.get(0) == plan.focusedStep(),
                "Sorting groups both grinders while the marker tracks a single recipe");
        ItemStack[] splitInventory = new ItemStack[36];
        splitInventory[9] = new ItemStack(Items.iron_ingot, 3);
        splitInventory[10] = new ItemStack(Items.gold_ingot, 4);
        splitInventory[11] = splitInventory[9].copy();
        InputHints.Backgrounds highlights = new InputHints.Backgrounds();
        InputHints.order(splitInventory, plan.focusedBatch, new int[27], null, highlights);
        check(!highlights.colors(splitInventory[9], 0).isEmpty() && highlights.colors(splitInventory[11], 0).isEmpty(),
                "An equal surplus stack in the backpack remains unmarked");
        Map<ChunkPosition, List<Plan.Step>> matching = new HashMap<>();
        matching.put(LEFT, plan.steps);
        InputHints.scopeWindow(plan, matching);
        check(matching.get(LEFT).equals(plan.focusedBatch) && matching.get(LEFT).size() == 2,
                "Machine hints retain both compatible products in the same order as the batch preview");
        ItemStack incompatible = new ItemStack(Items.coal, 2);
        InputAllocation local = new InputAllocation(Arrays.asList(splitInventory[9], splitInventory[10], incompatible), null);
        local.allocate(machine(orderedPort(LEFT, MachineSnapshot.ITEM, 0, Collections.emptyList(), Collections.emptyList())),
                LEFT, plan.displaySteps, true);
        check(local.steps().equals(plan.focusedBatch) && !local.hints.containsKey(incompatible),
                "An independently matched machine never mixes circuit zero with circuit-free grinding");
        MachineRecipePanel.Rotation carousel = new MachineRecipePanel.Rotation();
        check(carousel.select(plan.focusedBatch, 0, true) == 0 && carousel.select(plan.focusedBatch, 4000, false) == 1
                && carousel.select(new ArrayList<>(plan.focusedBatch), 4100, false) == 1,
                "Rebuilding an identical group keeps the current animation");
        Plan.Step alternate = plan.steps.stream().filter(step -> step.recipeId != null && step.items.get(0).icon.getItem() == Items.paper)
                .findFirst().get();
        check(carousel.select(Arrays.asList(plan.focusedStep(), alternate), 4200, false) == 0,
                "Replacing a sibling with a different product resets the animation even at the same batch size");
        MachineRecipePanel.Rotation rotation = new MachineRecipePanel.Rotation();
        check(rotation.select(plan.preview, 2, 0, true) == 0 && rotation.select(plan.preview, 2, 4000, false) == 1,
                "The shared panel starts on the selected product then rotates to its sibling");
        MachineRecipePanel.Rotation paused = new MachineRecipePanel.Rotation();
        paused.select(plan.preview, 2, 0, false);
        paused.pause(1000);
        check(paused.progress(6000, 120) == 30 && paused.select(plan.preview, 2, 6000, false) == 0
                && paused.progress(6000, 120) == 30 && paused.select(plan.preview, 2, 8999, false) == 0
                && paused.select(plan.preview, 2, 9000, false) == 1,
                "Hover freezes the page indicator and resumes the remaining time");
        rotation.pause(7900);
        check(rotation.select(plan.preview, 2, 8000, false) == 1 && rotation.select(plan.preview, 1, 8100, false) == 0,
                "Hover pauses rotation and shrinking the group resets the selected index");
        Plan next = new PlanSolver(chain, Collections.emptySet()).calculate(
                ItemStackAmount.of(Collections.singletonList(new ItemStack(Items.gold_ingot, 4))),
                new ItemStackAmount(), chain.get(0).recipeId);
        check(next.canPreview() && next.focusedBatch.size() == 1 && next.focusedStep().items.get(0).icon.getItem() == Items.diamond,
                "After the first material is loaded the remaining compatible product takes over");
        inventory[9] = new ItemStack(Items.iron_ingot, 10);
        inventory[10] = new ItemStack(Items.gold_ingot, 10);
        int[] counts = new int[27];
        InputHints.order(inventory, plan.focusedBatch, counts);
        check(counts[0] + counts[1] == 7 && counts[2] == 7 && counts[3] == 6,
                "Sorting reserves all planned crafts for each recipe");
        chain.clear();
        addPullRecipe(chain, "gt.recipe.macerator", new ItemStack(Items.diamond), 4,
                new ItemStack(Items.iron_ingot, 3));
        addPullRecipe(chain, "gt.recipe.macerator", new ItemStack(Items.paper), 2, new ItemStack(Items.coal));
        plan = new PlanSolver(chain, Collections.emptySet()).calculate(ItemStackAmount.of(Arrays.asList(inventory)),
                new ItemStackAmount());
        InputHints.order(inventory, plan.focusedBatch, counts);
        check(counts[0] == 9 && counts[1] == 1 && "3/4".equals(plan.focusedStep().roundLabel()),
                "Ten ingots cover three complete rounds of three, with one spare");
        chain.clear();
        addPullRecipe(chain, "press", new ItemStack(Items.diamond), 3, new ItemStack(Items.iron_ingot));
        addPullRecipe(chain, "mixer", new ItemStack(Items.diamond), 2, new ItemStack(Items.iron_ingot, 2));
        inventory[9] = new ItemStack(Items.iron_ingot, 4);
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(chain, Collections.emptySet()),
                ItemStackAmount.of(Arrays.asList(inventory)), stock, MachineFluids.EMPTY, null, inventory);
        check(result.getOrDefault(iron, 0) == 3, "Two same-output routes share carried stock exactly once");
    }

    private static void checkRecipeBatches() {
        List<BookmarkItem> chain = new ArrayList<>();
        ItemStack iron = new ItemStack(Items.iron_ingot, 3);
        ItemStack gold = new ItemStack(Items.gold_ingot, 2);
        addPullRecipe(chain, "press", new ItemStack(Items.diamond), 100, iron, gold);
        addPullRecipe(chain, "mixer", new ItemStack(Items.emerald), 4, new ItemStack(Items.stick));
        ItemStack[] inventory = new ItemStack[36];
        Arrays.fill(inventory, new ItemStack(Items.coal, 64));
        inventory[9] = null;
        inventory[10] = null;
        ItemStackAmount stock = ItemStackAmount.of(Arrays.asList(new ItemStack(Items.iron_ingot, 300),
                new ItemStack(Items.gold_ingot, 200), new ItemStack(Items.stick, 20)));
        ItemStackAmount result = CraftableMaterialPull.selectRecipe(new MaterialChain(chain, Collections.emptySet()),
                ItemStackAmount.of(Arrays.asList(inventory)), stock, MachineFluids.EMPTY, "press", inventory);
        check(result.size() == 2 && result.getOrDefault(iron, 0) == 63 && result.getOrDefault(gold, 0) == 42,
                "Two free slots fit exactly 21 complete rounds of the press recipe");
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(chain, Collections.emptySet()),
                ItemStackAmount.of(Arrays.asList(inventory)), stock, MachineFluids.EMPTY, "mixer", inventory);
        check(result.size() == 1 && result.getOrDefault(new ItemStack(Items.stick), 0) == 4,
                "The filter selects only the mixer recipe");
        Arrays.fill(inventory, null);
        inventory[9] = new ItemStack(Items.stick, 2);
        ItemStackAmount held = ItemStackAmount.of(Arrays.asList(inventory));
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(chain, Collections.emptySet()),
                held, stock, MachineFluids.EMPTY, null, inventory);
        check(result.size() == 1 && result.getOrDefault(inventory[9], 0) == 2,
                "An existing half batch takes priority and only the missing sticks are requested");
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(chain, Collections.emptySet()),
                held, stock, MachineFluids.EMPTY, "press", inventory);
        check(result.size() == 2 && result.getOrDefault(iron, 0) == 300, "Carried items cannot bypass a machine filter");
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(chain, Collections.emptySet()),
                held, ItemStackAmount.of(Arrays.asList(iron, gold)), MachineFluids.EMPTY, null, inventory);
        check(result.size() == 2 && result.getOrDefault(iron, 0) == 3, "Skip an unavailable preferred recipe");

        chain.clear();
        addPullRecipe(chain, new ItemStack(Items.wooden_pickaxe), 2, new ItemStack(Items.stick, 2));
        addPullRecipe(chain, new ItemStack(Items.wooden_sword), 3, new ItemStack(Items.stick), new ItemStack(Items.gold_ingot));
        addPullRecipe(chain, new ItemStack(Items.stick, 4), 1, new ItemStack(Blocks.planks, 2));
        ItemStack planks = new ItemStack(Blocks.planks, 64);
        inventory[9] = new ItemStack(Blocks.planks, 1);
        MaterialChain shared = new MaterialChain(chain, Collections.emptySet());
        result = CraftableMaterialPull.selectRecipe(shared,
                ItemStackAmount.of(Arrays.asList(inventory)), ItemStackAmount.of(Collections.singletonList(planks)),
                MachineFluids.EMPTY, null, inventory);
        check(result.size() == 1 && result.getOrDefault(planks, 0) == 3,
                "Seven sticks shared by two products take both four-stick rounds together, less the carried plank");
        chain.clear();
        addPullRecipe(chain, "press", new ItemStack(Items.stick), 2, iron);
        addPullRecipe(chain, "mixer", new ItemStack(Items.stick), 3, gold);
        addPullRecipe(chain, "mixer", new ItemStack(Items.coal), 4, new ItemStack(Items.emerald));
        inventory[9] = new ItemStack(Items.iron_ingot);
        ItemStackAmount supplies = ItemStackAmount.of(Arrays.asList(new ItemStack(Items.iron_ingot, 30),
                new ItemStack(Items.gold_ingot, 30), new ItemStack(Items.emerald, 20)));
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(chain, Collections.emptySet()),
                ItemStackAmount.of(Arrays.asList(inventory)), supplies, MachineFluids.EMPTY, null, inventory);
        check(result.size() == 2 && result.getOrDefault(iron, 0) == 5 && result.getOrDefault(gold, 0) == 6,
                "Combine same-output routes without taking inputs for other products");
        Arrays.fill(inventory, new ItemStack(Items.coal, 64));
        inventory[9] = null;
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(chain, Collections.emptySet()),
                ItemStackAmount.of(Arrays.asList(inventory)), supplies, MachineFluids.EMPTY, null, inventory);
        check(result.size() == 1 && result.getOrDefault(iron, 0) == 6,
                "Two same-output routes cannot both reserve the last inventory slot");
        Arrays.fill(inventory, null);
        inventory[9] = new ItemStack(Items.gold_ingot, 1);
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(chain, Collections.emptySet()),
                ItemStackAmount.of(Arrays.asList(inventory)), supplies, MachineFluids.EMPTY, "mixer", inventory);
        check(result.size() == 1 && result.getOrDefault(gold, 0) == 5,
                "Merging a product respects the selected machine and subtracts held stock");
    }

    private static void checkPreparationTreeOrder() {
        String press = "gt.recipe.metalbender";
        String mill = "gt.recipe.wiremill";
        ItemStack log = new ItemStack(Blocks.log);
        ItemStack plank = new ItemStack(Blocks.planks);
        ItemStack stick = new ItemStack(Items.stick);
        ItemStack iron = new ItemStack(Items.iron_ingot);
        ItemStack[] inventory = new ItemStack[36];
        List<BookmarkItem> tree = new ArrayList<>();
        // A parent can already run one round. It must not outrank a deeper, unfinished branch.
        addPullRecipe(tree, press, new ItemStack(Items.diamond), 6, stick);
        addPullRecipe(tree, mill, stick, 1, plank);
        addPullRecipe(tree, press, plank, 1, log);
        inventory[9] = stick.copy();
        ItemStackAmount stock = ItemStackAmount.of(Arrays.asList(new ItemStack(Items.stick, 1),
                new ItemStack(Blocks.planks, 1), new ItemStack(Blocks.log, 16)));
        boolean preference = Settings.preferCarried;
        try {
            for (boolean prefer : new boolean[] {true, false}) {
                Settings.preferCarried = prefer;
                for (String filter : new String[] { null, press }) {
                    ItemStackAmount result = CraftableMaterialPull.selectRecipe(new MaterialChain(tree, Collections.emptySet()),
                            Backpack.count(inventory), stock, MachineFluids.EMPTY, filter, inventory);
                    check(result.size() == 1 && result.getOrDefault(log, 0) == 3,
                            "Deepest pending material comes first, without mixing a same-machine parent");
                }
            }
        } finally {
            Settings.preferCarried = preference;
        }
        ItemStackAmount result = CraftableMaterialPull.selectRecipe(new MaterialChain(tree, Collections.emptySet()),
                Backpack.count(inventory), stock, MachineFluids.EMPTY, mill, inventory);
        check(result.size() == 1 && result.getOrDefault(plank, 0) == 1,
                "A machine filter restricts bottom-up selection to eligible steps");
        inventory[10] = new ItemStack(Blocks.log, 3);
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(tree, Collections.emptySet()),
                Backpack.count(inventory), stock, MachineFluids.EMPTY, null, inventory);
        check(result.size() == 1 && result.getOrDefault(plank, 0) == 1,
                "A fully carried bottom step does not prevent the next feasible level");
        inventory[10] = null;
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(tree, Collections.emptySet()),
                Backpack.count(inventory), ItemStackAmount.of(Collections.singletonList(new ItemStack(Items.stick, 5))),
                MachineFluids.EMPTY, null, inventory);
        check(result.size() == 1 && result.getOrDefault(stick, 0) == 5,
                "Existing intermediates bypass completed levels");
        tree.clear();
        // A shallow branch appears first in the bookmark list and has a better backpack score.
        addPullRecipe(tree, "assemble", new ItemStack(Items.diamond), 2, stick, iron);
        addPullRecipe(tree, press, iron, 1, new ItemStack(Items.coal, 2));
        addPullRecipe(tree, mill, stick, 1, plank);
        addPullRecipe(tree, press, plank, 1, log);
        inventory[9] = new ItemStack(Items.coal, 1);
        stock = ItemStackAmount.of(Arrays.asList(new ItemStack(Items.coal, 9), new ItemStack(Blocks.log, 8)));
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(tree, Collections.emptySet()),
                Backpack.count(inventory), stock, MachineFluids.EMPTY, null, inventory);
        check(result.size() == 1 && result.getOrDefault(log, 0) == 2,
                "Uneven branches start at the deepest level even when a shallower machine matches");
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(tree, Collections.emptySet()),
                Backpack.count(inventory), ItemStackAmount.of(Collections.singletonList(new ItemStack(Items.coal, 9))),
                MachineFluids.EMPTY, null, inventory);
        check(result.size() == 1 && result.getOrDefault(new ItemStack(Items.coal), 0) == 3,
                "An unavailable deepest branch does not block another feasible branch");

        // Planks feed both the final product and its stick component. Count both demands
        // at the deeper occurrence and group the sibling with the same setup only.
        tree.clear();
        ItemStack gold = new ItemStack(Items.gold_ingot);
        ItemStack sand = new ItemStack(Blocks.sand);
        addPullRecipe(tree, "assemble", new ItemStack(Items.diamond), 2, plank, stick, iron);
        addPullRecipe(tree, press, plank, 1, log);
        addPullRecipe(tree, press, iron, 1, new ItemStack(Items.coal, 2));
        addPullRecipe(tree, mill, stick, 1, plank, gold);
        addPullRecipe(tree, press, gold, 1, sand);
        stock = ItemStackAmount.of(Arrays.asList(new ItemStack(Items.coal, 9), new ItemStack(Blocks.log, 8),
                new ItemStack(Blocks.sand, 10)));
        result = CraftableMaterialPull.selectRecipe(new MaterialChain(tree, Collections.emptySet()),
                Backpack.count(inventory), stock, MachineFluids.EMPTY, press, inventory);
        check(result.size() == 2 && result.getOrDefault(log, 0) == 4 && result.getOrDefault(sand, 0) == 2,
                "Shared components inherit the deepest use and group only with siblings on that level");
    }

    private static void checkCraftableMaterialPull() {
        ItemStack log = new ItemStack(Blocks.log);
        ItemStack planks = new ItemStack(Blocks.planks);
        ItemStack sticks = new ItemStack(Items.stick);
        ItemStack diamonds = new ItemStack(Items.diamond);
        List<BookmarkItem> chain = new ArrayList<>();
        addPullRecipe(chain, new ItemStack(Items.diamond_pickaxe), 1, new ItemStack(Items.diamond, 3),
                new ItemStack(Items.stick, 2));
        addPullRecipe(chain, new ItemStack(Items.stick, 4), 1, new ItemStack(Blocks.planks, 2));
        addPullRecipe(chain, new ItemStack(Blocks.planks, 4), 1, log);
        ItemStackAmount result = pulled(chain, Collections.emptyList(), log, new ItemStack(Items.diamond, 3));
        check(result.size() == 1 && result.getOrDefault(log, 0) == 1,
                "Diamond pickaxe pulls only the log before planks and sticks exist");
        result = pulled(chain, Collections.emptyList(), new ItemStack(Items.diamond, 3), new ItemStack(Items.stick, 2));
        check(result.size() == 2 && result.getOrDefault(diamonds, 0) == 3 && result.getOrDefault(sticks, 0) == 2,
                "Intermediates already in the container make the pickaxe directly craftable");

        result = pulled(chain, Arrays.asList(new ItemStack(Items.diamond, 3), new ItemStack(Items.stick, 2)),
                new ItemStack(Items.diamond, 3), new ItemStack(Items.stick, 2), log);
        check(result.isEmpty(), "Materials already in the player inventory are not pulled again");
        result = pulled(chain, Arrays.asList(diamonds, new ItemStack(Items.stick, 2)), new ItemStack(Items.diamond, 3), log);
        check(result.size() == 1 && result.getOrDefault(diamonds, 0) == 2,
                "Player stock is reserved before matching storage and only the missing diamonds are pulled");

        chain.clear();
        addPullRecipe(chain, new ItemStack(Items.wooden_pickaxe), 2, new ItemStack(Blocks.planks, 3),
                new ItemStack(Items.stick, 2));
        addPullRecipe(chain, new ItemStack(Items.stick, 4), 1, new ItemStack(Blocks.planks, 2));
        result = pulled(chain, Collections.emptyList(), new ItemStack(Blocks.planks, 3));
        check(result.size() == 1 && result.getOrDefault(planks, 0) == 2,
                "The woodworking step takes two planks and leaves the remainder for the blocked pickaxe");
        result = pulled(chain, Collections.singletonList(new ItemStack(Items.stick, 2)), new ItemStack(Blocks.planks, 4));
        check(result.size() == 1 && result.getOrDefault(planks, 0) == 2,
                "The upstream craft gets first use of shared stock and no incomplete batch is taken");
        result = pulled(chain, Collections.singletonList(new ItemStack(Items.stick, 2)), new ItemStack(Blocks.planks, 5));
        check(result.size() == 1 && result.getOrDefault(planks, 0) == 5,
                "After the upstream craft, enough real stock can cover one complete pickaxe");
        result = pulled(chain, Collections.singletonList(planks), new ItemStack(Blocks.planks, 3));
        check(result.size() == 1 && result.getOrDefault(planks, 0) == 1,
                "Only the difference for a full batch is pulled when the player has some materials");
        check(pulled(chain, Collections.emptyList(), planks).isEmpty(), "No material is pulled for a partial batch");
    }

    private static ItemStackAmount pulled(List<BookmarkItem> chain, List<ItemStack> player, ItemStack... storage) {
        return CraftableMaterialPull.select(new MaterialChain(chain, Collections.emptySet()),
                ItemStackAmount.of(player), ItemStackAmount.of(Arrays.asList(storage)), MachineFluids.EMPTY);
    }

    private static void checkFluidPull() {
        new ItemFluidDisplay();
        List<BookmarkItem> chain = new ArrayList<>();
        ItemStack iron = new ItemStack(Items.iron_ingot);
        ItemStack gold = new ItemStack(Items.gold_ingot);
        ItemStack bucket = new ItemStack(Items.water_bucket);
        ItemStack water = ItemFluidDisplay.createStack(FluidRegistry.WATER, 750);
        addPullRecipe(chain, "mixer", new ItemStack(Items.diamond), 4, iron, gold, water);
        MaterialChain recipe = new MaterialChain(chain, Collections.emptySet());
        ItemStackAmount held = new ItemStackAmount();
        held.put(iron, 4);
        ItemStackAmount source = new ItemStackAmount();
        source.put(gold, 4);
        MachineSnapshot half = machine(port(LEFT, -1, false, stock(FluidRegistry.WATER, 1500)));
        MachineFluids fluids = mixer(half);
        check(CraftableMaterialPull.select(recipe, held, source, MachineFluids.EMPTY).isEmpty(),
                "No batch is possible without water");
        ItemStackAmount result = CraftableMaterialPull.select(recipe, held, source, fluids);
        check(result.size() == 1 && result.getOrDefault(gold, 0) == 2,
                "Machine fluid enables two batches with one item held and the other in storage");
        check(CraftableMaterialPull.select(recipe, held, source, MachineFluids.EMPTY).isEmpty(),
                "Removing the tank immediately invalidates the previous craft");
        source.put(bucket, 4);
        result = CraftableMaterialPull.select(recipe, held, source, fluids);
        check(result.size() == 2 && result.getOrDefault(gold, 0) == 4 && result.getOrDefault(bucket, 0) == 2,
                "Only whole containers needed to cover the remaining 1500 mB are pulled");
        held.add(bucket);
        result = CraftableMaterialPull.select(recipe, held, source, fluids);
        check(result.getOrDefault(bucket, 0) == 1, "A held bucket covers 1000 mB of the residual demand");
        held.put(gold, 4);
        check(CraftableMaterialPull.select(recipe, held, source, mixer(machine(port(LEFT, -1, false,
                stock(FluidRegistry.WATER, 3000))))).isEmpty(), "A fully stocked recipe pulls nothing extra");
        held.remove(gold);
        held.remove(bucket);
        source.remove(bucket);
        MachineSnapshot other = machine(port(RIGHT, -1, false, stock(FluidRegistry.WATER, 1500)));
        check(CraftableMaterialPull.select(recipe, held, source, mixer(half, other)).getOrDefault(gold, 0) == 2,
                "Tanks on separate machines are not pooled");
        check(CraftableMaterialPull.select(recipe, held, source, mixer(machine(port(LEFT, 1, false,
                stock(FluidRegistry.WATER, 500)), port(RIGHT, 2, false, stock(FluidRegistry.WATER, 500))))).isEmpty(),
                "Different hatch colors cannot supply one batch");
        check(CraftableMaterialPull.select(recipe, held, source, mixer(machine(port(LEFT, -1, true,
                stock(FluidRegistry.WATER, 500)), port(RIGHT, -1, true, stock(FluidRegistry.WATER, 500))))).isEmpty(),
                "Two network views do not duplicate the same fluid");
        chain.clear();
        addPullRecipe(chain, "mixer", new ItemStack(Items.diamond), 1, gold, bucket);
        check(CraftableMaterialPull.select(new MaterialChain(chain, Collections.emptySet()), held, source, fluids).isEmpty(),
                "Tank contents cannot substitute for a recipe that consumes a physical bucket");
        chain.clear();
        addPullRecipe(chain, "mixer", new ItemStack(Items.diamond), 1, gold, water);
        addPullRecipe(chain, "mixer", new ItemStack(Items.stick), 1, iron, gold, water);
        result = CraftableMaterialPull.select(new MaterialChain(chain, Collections.emptySet()), held, source,
                mixer(machine(port(LEFT, -1, false, stock(FluidRegistry.WATER, 750)))));
        check(result.getOrDefault(gold, 0) == 1, "Two steps cannot spend the same tank twice");
        ItemFluidContainer canister = new ItemFluidContainer(0, 8000);
        canister.setMaxStackSize(1);
        Item.itemRegistry.addObject(23100, "neikit:test_canister", canister);
        ItemStack can = new ItemStack(canister);
        canister.fill(can, stock(FluidRegistry.WATER, 1900), true);
        source.put(can, 1);
        result = CraftableMaterialPull.select(new MaterialChain(chain, Collections.emptySet()), held, source,
                MachineFluids.EMPTY);
        check(result.getOrDefault(gold, 0) == 2 && result.getOrDefault(can, 0) == 1,
                "Two complete recipes share one partially filled canister and request it once");
        source.remove(can);
        source.put(bucket, 1);
        check(CraftableMaterialPull.select(new MaterialChain(chain, Collections.emptySet()), held, source,
                MachineFluids.EMPTY).getOrDefault(gold, 0) == 1, "A fixed-volume bucket is consumed as a unit");
        chain.clear();
        addPullRecipe(chain, "mixer", new ItemStack(Items.diamond), 1, gold, bucket);
        source.remove(bucket);
        source.put(can, 1);
        check(CraftableMaterialPull.select(new MaterialChain(chain, Collections.emptySet()), held, source,
                MachineFluids.EMPTY).isEmpty(), "A canister of water is not a water bucket");
        chain.clear();
        ItemStack lava = ItemFluidDisplay.createStack(FluidRegistry.LAVA, 500);
        addPullRecipe(chain, "mixer", new ItemStack(Items.diamond), 1, gold, iron, water, lava);
        recipe = new MaterialChain(chain, Collections.emptySet());
        MachineSnapshot lavaTank = machine(port(RIGHT, -1, false, stock(FluidRegistry.LAVA, 500)));
        result = CraftableMaterialPull.select(recipe, held, source, mixer(half, lavaTank));
        check(result.getOrDefault(gold, 0) == 1 && result.getOrDefault(can, 0) == 1,
                "Prefer the machine supplying the missing fluid even when another stores more of the carried fluid");
        source.remove(can);
        check(CraftableMaterialPull.select(recipe, held, source, mixer(half, lavaTank)).isEmpty(),
                "A second machine cannot supply the other fluid for the same batch");
        MachineSnapshot dual = machine(directDualPort(LEFT, Collections.emptyList(),
                Arrays.asList(stock(FluidRegistry.WATER, 750), stock(FluidRegistry.LAVA, 500))));
        check(CraftableMaterialPull.select(recipe, held, source, mixer(dual)).getOrDefault(gold, 0) == 1,
                "One direct dual port can supply both fluids");
        check(CraftableMaterialPull.select(recipe, held, source,
                new MachineFluids(Collections.singletonMap("other", Collections.singletonList(dual)))).isEmpty(),
                "A nearby machine of an unrelated category gives no credit");
        chain.clear();
        ItemStack lavaBucket = new ItemStack(Items.lava_bucket);
        addPullRecipe(chain, "mixer", new ItemStack(Items.diamond), 1, gold, bucket,
                ItemFluidDisplay.createStack(FluidRegistry.WATER, 400), lava);
        source.add(bucket);
        source.add(lavaBucket);
        result = CraftableMaterialPull.select(new MaterialChain(chain, Collections.emptySet()), held, source,
                mixer(lavaTank, half));
        check(result.getOrDefault(bucket, 0) == 1 && result.getOrDefault(lavaBucket, 0) == 1
                        && result.getOrDefault(gold, 0) == 1,
                "Reserve the required bucket before choosing a machine to supply the remaining tank inputs");
        source.remove(bucket);
        source.remove(lavaBucket);
        chain.clear();
        addPullRecipe(chain, "mixer", new ItemStack(Items.diamond), 1, gold, iron, water);
        addPullRecipe(chain, "pump", water, 1, new ItemStack(Items.emerald));
        source.add(new ItemStack(Items.emerald));
        result = CraftableMaterialPull.select(new MaterialChain(chain, Collections.emptySet()), held, source, fluids);
        check(result.size() == 1 && result.getOrDefault(gold, 0) == 1,
                "Fluid already in a mixer removes the need to pull inputs for its upstream fluid producer");
        Item cell = new ItemFluidContainer(0, 1000);
        Item.itemRegistry.addObject(23101, "neikit:test_cell", cell);
        ItemStack filledCell = new ItemStack(cell);
        FluidContainerRegistry.registerFluidContainer(stock(FluidRegistry.WATER, 1000), filledCell,
                new ItemStack(cell, 1, 1));
        PreparationLayoutChecks.checkFluidShares(can, fluids, filledCell);
        checkCellInputs(filledCell, can, half);
    }

    private static void checkCellInputs(ItemStack cell, ItemStack can, MachineSnapshot tank) {
        ItemStack pair = cell.copy();
        pair.stackSize = 2;
        ItemStack bucket = new ItemStack(Items.water_bucket);
        ItemStack water = ItemFluidDisplay.createStack(FluidRegistry.WATER, 1000);
        ItemStackAmount held = ItemStackAmount.of(Arrays.asList(can, bucket));
        ItemStackAmount staged = new ItemStackAmount();
        List<BookmarkItem> chain = new ArrayList<>();
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.diamond), 1, pair);
        BookmarkItem input = chain.get(1);
        input.permutations = BookmarkItem.Builder.generatePermutations(can);
        check(!MaterialChain.matchesForm(BookmarkItem.of(-1, can), input)
                        && !MaterialChain.matchesForm(BookmarkItem.of(-1, water), input)
                        && MaterialChain.matchesForm(BookmarkItem.of(-1, cell), input),
                "A collapsed NEI fluid key cannot turn the original cell into a canister or a fluid display");
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.paper), 1, new ItemStack(Items.coal));
        PlanSolver solver = new PlanSolver(chain, Collections.emptySet());
        Plan.Step step = diamondStep(solver.calculate(held, staged));
        check(step.status == Plan.Status.WAITING && step.machineDemands.get(0).shortfall == 2
                        && step.carriedCrafts == 0,
                "A canister and bucket containing enough water cannot pay for two water cells");
        check(step.sortInputs.get(0).get(0).stackSize == 2,
                "Sort physical cell counts without a second conversion from millibuckets");
        staged.add(cell);
        step = diamondStep(solver.calculate(held, staged));
        check(step.status == Plan.Status.WAITING && step.machineDemands.get(0).shortfall == 1,
                "One staged cell leaves one missing regardless of other water");
        staged.add(cell);
        step = diamondStep(solver.calculate(held, staged));
        check(step.status == Plan.Status.STAGED && step.machineDemands.get(0).staged == 2,
                "The tracker credits only the real cells in preparation");
        ItemStackAmount result = CraftableMaterialPull.select(new MaterialChain(chain, Collections.emptySet()),
                held, staged, new MachineFluids(Collections.singletonMap("item.iron_ingot.name", Collections.singletonList(tank))));
        check(result.size() == 1 && result.getOrDefault(cell, 0) == 2,
                "Pull both cells even when tank and backpack water are available");
        InputAllocation loading = new InputAllocation(Arrays.asList(can, bucket, pair), null);
        loading.allocate(machine(directDualPort(LEFT, Collections.emptyList(), Collections.singletonList(stock(FluidRegistry.WATER, 1500)))), null, Collections.singletonList(step));
        check(loading.hints.size() == 1 && loading.hints.containsKey(pair),
                "Only the matching physical cell stack is highlighted");

        chain.clear();
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.diamond), 1, water, cell);
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.paper), 1, new ItemStack(Items.coal));
        held = ItemStackAmount.of(Arrays.asList(cell, can));
        step = diamondStep(new PlanSolver(chain, Collections.emptySet()).calculate(held, new ItemStackAmount()));
        check(step.status == Plan.Status.READY && step.carriedCrafts == 1 && step.sortInputs.size() == 1,
                "Reserve an explicit cell before allocating loose water even when water is listed first");
        chain.clear();
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.diamond), 1, cell);
        addPullRecipe(chain, "pump", water, 1, new ItemStack(Items.emerald));
        MaterialChain dependencies = new MaterialChain(chain, Collections.emptySet());
        check(!dependencies.preferredItems.containsKey(dependencies.recipeIngredients.get(0)),
                "Producing tank water cannot supply a consuming recipe's water cell");
        addPullRecipe(chain, "canner", cell, 1, new ItemStack(Items.redstone));
        dependencies = new MaterialChain(chain, Collections.emptySet());
        BookmarkItem producer = dependencies.preferredItems.get(dependencies.recipeIngredients.get(0));
        check(producer != null && "canner".equals(producer.recipeId.getHandlerName()),
                "An actual water cell producer remains linked even when a water producer is also available");
    }

    private static MachineFluids mixer(MachineSnapshot... machines) {
        return new MachineFluids(Collections.singletonMap("mixer", Arrays.asList(machines)));
    }

    private static void checkExtractedRecipe() {
        List<BookmarkItem> chain = new ArrayList<>();
        ItemStack iron = new ItemStack(Items.iron_ingot);
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.stick), 1, iron);
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.diamond), 1, iron, new ItemStack(Items.gold_ingot));
        RecipeId picked = chain.get(2).recipeId;
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.coal), 1, new ItemStack(Items.emerald));
        PlanSolver solver = new PlanSolver(chain, Collections.emptySet());
        ItemStackAmount carried = ItemStackAmount.of(Collections.singletonList(new ItemStack(Items.iron_ingot, 2)));
        carried.add(new ItemStack(Items.gold_ingot));
        ItemStackAmount empty = new ItemStackAmount();
        check(picked.equals(solver.calculate(carried, empty).preview), "More matching kinds win over a shared input");
        RecipeId other = chain.get(0).recipeId;
        check(other.equals(solver.calculate(carried, empty, other).preview), "Explicit extraction beats a closer match");
        Plan automatic = solver.calculate(carried, empty);
        check(picked.equals(automatic.preview),
                "Inventory matching resumes without an extraction");
        Plan plan = solver.calculate(carried, empty, picked);
        check(picked.equals(plan.preview) && plan.displaySteps.get(0) == diamondStep(plan),
                "An extraction focuses the exact recipe even when two recipes share an input");
        check(plan.canPreview() && plan.focusedStep().carriedCrafts > 0, "Complete carried ingredients allow animation");
        ItemStackAmount onlyIron = ItemStackAmount.of(Collections.singletonList(iron));
        Plan incomplete = solver.calculate(onlyIron, empty, picked);
        check(incomplete.canPreview() && other.equals(incomplete.preview),
                "A stale pin cannot hide a recipe that can be crafted now");
        Plan missing = solver.calculate(ItemStackAmount.of(Collections.singletonList(new ItemStack(Items.gold_ingot))),
                empty, picked);
        check(!missing.canPreview() && missing.focusedStep().missingInput.getItem() == Items.iron_ingot
                && missing.focusedStep().missingAmount == 1,
                "The closest incomplete recipe reports the ingredient needed for one craft without animation");
        check(plan.focusedStep() == diamondStep(plan), "Tracker and machine markers share the exact selected step");
        check(solver.calculate(carried, empty, other).focusedStep().items.get(0).icon.getItem() == Items.stick,
                "Changing focus switches steps even for the same machine type");
        check(solver.calculate(empty, carried).focusedStep() == null, "No active recipe means no world markers");
        check(InputHints.inventoryPlan(null) == null, "Closing inventory hides its recipe preview");
        check(InputHints.matchesPreview(plan, Collections.singletonList(Collections.singletonList(diamondStep(plan)))),
                "Matching machine shows the selected recipe");
        check(!InputHints.matchesPreview(plan, Collections.singletonList(plan.displaySteps.subList(1, plan.displaySteps.size()))),
                "Unrelated machine keeps bookmarks");
        check(InputHints.matchesPreview(automatic, Collections.singletonList(automatic.steps)),
                "A carried match also previews at the corresponding machine");
        check(RecipeAnimation.Frame.fit(160, 80, 80, 60).local(36, 20) == 32
                && RecipeAnimation.Frame.fit(160, 80, 160, 150).local(19, 20) == -1,
                "Scaled hover coordinates account for panel origin and outside edges");
        check(solver.calculate(empty, empty, picked).preview == null, "Empty inventory clears the preview");
    }

    private static void checkInventoryDisplay() {
        codechicken.nei.Widget background = new codechicken.nei.Widget() {
            @Override public void draw(int x, int y) {}
        };
        codechicken.nei.Widget popup = new codechicken.nei.Widget() {
            @Override public void draw(int x, int y) {}
        };
        background.z = MachineRecipePanel.BACKGROUND_LAYER;
        popup.z = -1;
        check(new codechicken.nei.WidgetZOrder(false).compare(background, popup) < 0,
                "The recipe renders behind even a negative-layer control");
        check(new codechicken.nei.WidgetZOrder(true).compare(background, popup) > 0,
                "Controls receive mouse events before the recipe");

        java.awt.Rectangle preview = MachineRecipePanel.freeRows(9, 22, 6, 10, 3, 18, 194);
        check(preview != null && preview.y > 22 + 3 * 18 && preview.getMaxY() < 194 && preview.width == 108,
                "Only unused rows below bookmarks are available for the preview");
        check(MachineRecipePanel.freeRows(9, 22, 6, 10, 10, 18, 194) == null,
                "Full bookmark pages are never resized or covered");
        check(MachineRecipePanel.freeRows(9, 22, 6, 10, 0, 18, 194).y == 24,
                "An empty bookmark page retains the original header and footer");
        check(RecipeAnimation.Frame.fit(160, 80, 80, 60).local(66, 30 + MachineRecipePanel.headerHeight(9)) == 16,
                "Machine title offsets scaled recipe hover coordinates");
        InputHints.Backgrounds colors = new InputHints.Backgrounds();
        ItemStack stack = new ItemStack(net.minecraft.init.Blocks.planks, 8, 0);
        colors.colors(stack, 1);
        check(colors.colors(stack.copy(), 0).isEmpty(),
                "Surplus stacks never inherit a reserved stack background even with equal counts");
        check(colors.colors(new ItemStack(net.minecraft.init.Blocks.planks, 2, 1), 0).isEmpty(), "Different variants do not inherit a tint");
        colors.colors(stack, 1);
        check(colors.colors(stack, 2).equals(Arrays.asList(1, 2)), "Shared colors are unique");
        colors.clear();
        check(colors.colors(stack, 0).isEmpty(), "Closing the screen clears stored colors");
    }

    private static void checkQuantityMatch() {
        List<BookmarkItem> chain = new ArrayList<>();
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.stick), 1, new ItemStack(Items.iron_ingot, 2));
        addPullRecipe(chain, "item.gold_ingot.name", new ItemStack(Items.diamond), 1, new ItemStack(Items.iron_ingot, 8));
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.coal), 1, new ItemStack(Items.emerald));
        RecipeId small = chain.get(0).recipeId;
        RecipeId large = chain.get(2).recipeId;
        PlanSolver solver = new PlanSolver(chain, Collections.emptySet());
        ItemStackAmount empty = new ItemStackAmount();
        ItemStackAmount carried = ItemStackAmount.of(Collections.singletonList(new ItemStack(Items.gold_ingot)));
        check(solver.calculate(carried, empty).preview == null, "Unrelated inventory does not focus any recipe");
        carried.add(new ItemStack(Items.iron_ingot, 7));
        check(small.equals(solver.calculate(carried, empty).preview), "Craftable wins over closer insufficient stock");
        carried.add(new ItemStack(Items.iron_ingot));
        check(large.equals(solver.calculate(carried, empty).preview), "Closest quantity wins for matching kinds");
        check(small.equals(solver.calculate(carried, empty, small).preview) && large.equals(solver.calculate(carried, empty).preview),
                "Removing explicit focus restores quantity ranking");
        check(solver.calculate(empty, carried).preview == null, "Staged stock does not count as carried");
    }

    private static void checkTrackerPriority() {
        List<BookmarkItem> chain = new ArrayList<>();
        ItemStack iron = new ItemStack(Items.iron_ingot, 2);
        ItemStack gold = new ItemStack(Items.gold_ingot);
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.stick), 1, new ItemStack(Items.emerald));
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.diamond), 8, iron, gold);
        PlanSolver solver = new PlanSolver(chain, Collections.emptySet());
        ItemStackAmount carried = new ItemStackAmount();
        ItemStackAmount staged = ItemStackAmount.of(Arrays.asList(new ItemStack(Items.iron_ingot, 16),
                new ItemStack(Items.gold_ingot, 8)));
        Plan plan = solver.calculate(carried, staged);
        check(plan.displaySteps.equals(plan.steps), "Staged items alone preserve tracker order");
        carried.add(iron);
        plan = solver.calculate(carried, staged);
        check(plan.displaySteps.get(0) == diamondStep(plan), "A partial match is shown when nothing is craftable");
        carried.add(gold);
        plan = solver.calculate(carried, staged);
        check(plan.displaySteps.get(0) == diamondStep(plan) && plan.steps.get(0).status == Plan.Status.GATHER,
                "One carried batch moves ahead of missing items without changing allocation order");
        plan = solver.calculate(carried, new ItemStackAmount());
        check(plan.displaySteps.get(0) == diamondStep(plan) && diamondStep(plan).status == Plan.Status.WAITING,
                "A partial order remains craftable even without staged stock");
        carried.add(new ItemStack(Items.iron_ingot, 14));
        carried.add(new ItemStack(Items.gold_ingot, 7));
        plan = solver.calculate(carried, staged);
        check(plan.displaySteps.get(0).status == Plan.Status.READY, "A fully carried order is listed first");
        plan = solver.calculate(new ItemStackAmount(), staged);
        check(plan.displaySteps.equals(plan.steps), "Removing carried ingredients restores the original order");
    }

    private static void checkStagedReadiness() {
        List<BookmarkItem> chain = new ArrayList<>();
        ItemStack iron = new ItemStack(Items.iron_ingot, 2);
        ItemStack gold = new ItemStack(Items.gold_ingot);
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.diamond), 1, iron, gold);
        // Keep a separate step pending so the standalone check does not load the recipe GUI.
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.stick), 1, new ItemStack(Items.emerald));
        PlanSolver solver = new PlanSolver(chain, Collections.emptySet());
        ItemStackAmount player = ItemStackAmount.of(Collections.singletonList(gold));
        ItemStackAmount staged = ItemStackAmount.of(Collections.singletonList(iron));
        Plan.Step recipe = diamondStep(solver.calculate(player, staged));
        check(recipe.status == Plan.Status.STAGED, "A recipe with enough stock across both inventories is purple");
        check(HudOverlay.color(recipe, true) == HudOverlay.color(Plan.Status.STAGED),
                "The workbench color preserves purple steps");
        check(MachineReadiness.evaluate(recipe, null).status == Plan.Status.STAGED,
                "Markers retain the staged status when machine inventory is unavailable");
        check(MachineReadiness.evaluate(recipe,
                machine(directDualPort(LEFT, Collections.singletonList(new ItemStack(Items.iron_ingot)),
                        Collections.emptyList()))).status == Plan.Status.STAGED,
                "A machine covering part of the staged amount still needs staged materials");
        check(MachineReadiness.evaluate(recipe,
                machine(directDualPort(LEFT, Collections.singletonList(iron), Collections.emptyList()))).status
                == Plan.Status.READY, "A machine with the staged quantity loaded no longer requires it");
        player.add(iron);
        check(diamondStep(solver.calculate(player, staged)).status == Plan.Status.READY,
                "Matching stock does not turn a recipe purple when the player already carries enough");
        player.remove(iron);
        staged.put(iron, 1);
        recipe = diamondStep(solver.calculate(player, staged));
        check(recipe.status == Plan.Status.WAITING, "Partial staged stock does not make a recipe ready");
        check(MachineReadiness.evaluate(recipe,
                machine(directDualPort(LEFT, Collections.singletonList(new ItemStack(Items.iron_ingot)),
                        Collections.emptyList()))).status == Plan.Status.STAGED,
                "Machine stock covers the true shortage before the remaining staged quantity");
    }

    private static void checkFavorites() throws IOException {
        File file = File.createTempFile("favorites", ".dat", new File("."));
        file.deleteOnExit();
        ConfigSet world = new ConfigSet(file);
        Set<String> mixer = Collections.singleton("mixer");
        MachineFavorites favorites = new MachineFavorites();
        favorites.load(world, -1);
        check(favorites.allows("mixer", RIGHT), "All compatible machines start visible");
        favorites.edit(mixer, LEFT, MachineFavorites.Edit.ADD);
        check(!favorites.allows("mixer", RIGHT) && favorites.allows("press", RIGHT),
                "A preference filters only its own recipe category");
        favorites.edit(mixer, RIGHT, MachineFavorites.Edit.ADD);
        favorites.load(world, 0);
        ChunkPosition other = new ChunkPosition(3, 64, -7);
        check(favorites.allows("mixer", other), "Preferences are local to a dimension");
        favorites.edit(mixer, other, MachineFavorites.Edit.ADD);
        favorites.load(new ConfigSet(file), -1);
        check(favorites.allows("mixer", LEFT) && favorites.allows("mixer", RIGHT) && !favorites.allows("mixer", other),
                "Multiple coordinates survive a world reload");
        RecipeMachines.Category category = new RecipeMachines.Category("mixer", Arrays.asList(
                new PositionedStack(new ItemStack(Blocks.wool, 1, 1), 0, 0),
                new PositionedStack(new ItemStack(Blocks.wool, 1, 2), 0, 0)));
        check(!category.matches(Blocks.wool, new ItemStack(Blocks.wool, 1, 3))
                && category.matches(Blocks.wool, new ItemStack(Blocks.wool, 1, 2)) && favorites.allows("mixer", LEFT),
                "A different compatible machine can reuse a favorite coordinate");
        favorites.edit(mixer, LEFT, MachineFavorites.Edit.ALL_OTHER);
        check(!favorites.allows("mixer", RIGHT) && favorites.allows("mixer", LEFT), "Keep only the targeted favorite");
        favorites.edit(mixer, RIGHT, MachineFavorites.Edit.ALL_OTHER);
        check(favorites.allows("mixer", other) && !favorites.edit(mixer, RIGHT, MachineFavorites.Edit.REMOVE),
                "Clearing other favorites never adds an unmarked target");
        favorites.edit(mixer, LEFT, MachineFavorites.Edit.ADD);
        favorites.edit(mixer, RIGHT, MachineFavorites.Edit.ADD);
        favorites.edit(mixer, LEFT, MachineFavorites.Edit.REMOVE);
        check(!favorites.allows("mixer", LEFT), "Removing one favorite keeps the others");
        favorites.edit(mixer, LEFT, MachineFavorites.Edit.ALL);
        check(favorites.allows("mixer", other), "Clearing a category restores automatic display");
        favorites.load(world, 0);
        check(!favorites.allows("mixer", LEFT), "Edits preserve other dimensions");
    }

    private static void checkRecipeTabs() throws IOException {
        Map<String, String> names = new LinkedHashMap<>();
        names.put("a", "Cutter");
        names.put("b", "Mixer");
        names.put("c", "Press");
        names.put("d", "Washer");
        RecipeTabLists lists = new RecipeTabLists(RecipeTabRules.EMPTY, names);
        lists.drop("c", true, 0);
        lists.drop("b", true, 0);
        lists.search("CUT");
        lists.drop("c", false, 0);
        check(lists.rows(false).equals(Collections.singletonList("a")), "Filtered drops immediately respect the search");
        lists.search("e");
        lists.drop("d", false, 0);
        lists.search("");
        check(lists.rows(false).equals(Arrays.asList("a", "d", "c")), "Filtering blocks tail reordering and preserves every row");
        lists.drop("c", false, 0);
        lists.toggle("a");
        RecipeTabRules rules = lists.rules();
        check(rules.tail.equals(Arrays.asList("c", "a", "d")), "Remaining tabs keep their custom order");

        List<String> original = Arrays.asList("a", "d", "c", "b");
        List<String> visible = rules.apply(new ArrayList<>(original), Function.identity(), null);
        check(visible.equals(Arrays.asList("b", "c", "d")),
                "A hidden first handler is absent before NEI chooses its default recipe");
        check(rules.apply(new ArrayList<>(original), Function.identity(), "a").get(2).equals("a"),
                "An explicit target gets a real tab for this query");
        check(rules.apply(new ArrayList<>(Collections.singletonList("a")), Function.identity(), null).isEmpty(),
                "An all-hidden query returns no handlers");
        lists.drop("b", false, 0);
        lists.toggle("a");
        visible = lists.rules().apply(new ArrayList<>(original), Function.identity(), null);
        check(visible.equals(original), "An empty priority list restores NEI ordering");

        File file = File.createTempFile("tabs", ".cfg", new File("."));
        file.deleteOnExit();
        Files.write(file.toPath(), Arrays.asList("machines {", "    B:manualAssign=true", "    I:radius=31", "}",
                "recipetabs {", "    S:order <", "        b", "     >", "    S:hidden <", "        a", "     >", "}"),
                StandardCharsets.UTF_8);
        ReflectionHelper.setPrivateValue(FMLInjectionData.class, null, new File("."), "minecraftHome");
        Settings.initialize(file);
        check(!Settings.file.hasKey("machines", "manualAssign") && Settings.machineRadius == 31,
                "Upgrading removes the retired machine setting and retains the marker radius");
        check(Settings.recipeTabs.order.equals(Collections.singletonList("b")) && Settings.recipeTabs.isHidden("a")
                && Settings.recipeTabs.tail.isEmpty(), "Older tab settings load with the native tail order");
        check(Settings.showReusableItems, "Reusable items are visible by default");
        check(Settings.mainInventoryOnly && Settings.depositRecipeOnly,
                "Existing configs protect the hotbar and surplus inventory by default");
        check(Settings.rotationSeconds == 4 && Settings.splitStacks && Settings.batchMachines && Settings.nextInput
                && Settings.inventoryPreview && Settings.machinePreview && Settings.tintPercent == 67,
                "Existing configs gain independent controls with compatible defaults");
        Settings.storeRecipeTabs(rules);
        Settings.sync();
        Settings.reload();
        Settings.file.getCategory(Settings.PREVIEWS).get("rotationSeconds").set(7);
        Settings.file.getCategory(Settings.PREVIEWS).get("machinePreview").set(false);
        Settings.file.getCategory(Settings.PREPARATION).get("splitStacks").set(false);
        Settings.sync();
        Settings.reload();
        check(!Settings.splitStacks && !Settings.machinePreview && Settings.inventoryPreview && Settings.rotationSeconds == 7,
                "Changing preview and sorting options persists independently");
        check(Settings.recipeTabs.sameAs(rules), "The tab lists and visibility survive a configuration reload");
    }

    private static void checkDiagnostics() throws IOException {
        Path folder = Files.createTempDirectory("neikit-log-test");
        Path current = folder.resolve("neikit.log");
        Path previous = folder.resolve("neikit.1.log");
        try {
            Diagnostics.LogFile log = new Diagnostics.LogFile(folder, 10, true);
            log.append("水单元");
            log.append("1234");
            log.append("5678");
            check(Files.size(previous) == 10 && Files.size(current) == 10,
                    "Rotate before UTF-8 bytes overflow the log and keep an exactly full file");
            log.append("new");
            check(Files.readAllLines(previous, StandardCharsets.UTF_8).equals(Arrays.asList("1234", "5678"))
                            && Files.size(current) == 4 && folder.toFile().list().length == 2,
                    "After repeated rotations only the two latest log files remain");
            new Diagnostics.LogFile(folder, 3, false).append("ok");
            check(!Files.exists(previous) && Files.size(current) == 3,
                    "Shrinking the log limit also limits pre-existing files");
            Diagnostics.initialize(folder.resolve("config").toFile(), "CLIENT");
            Diagnostics.configure(Settings.file);
            Diagnostics.detail("hidden_event");
            Diagnostics.info("withdrawal\nrequest");
            ThreadPoolExecutor writer = ReflectionHelper.getPrivateValue(Diagnostics.class, null, "WRITER");
            writer.submit(() -> {}).get(5, TimeUnit.SECONDS);
            Path active = folder.resolve("logs/neikit.log");
            String first = new String(Files.readAllBytes(active), StandardCharsets.UTF_8);
            check(first.contains("withdrawal request") && !first.contains("hidden_event"),
                    "Basic logging writes one line per event without verbose diagnostics");
            Settings.file.getCategory(Diagnostics.CATEGORY).get("detailed").set(true);
            Diagnostics.configure(Settings.file);
            ItemStack stack = new ItemStack(Items.iron_ingot);
            stack.setStackDisplayName("private_name");
            Diagnostics.detail("matched item=" + Diagnostics.item(stack));
            writer.submit(() -> {}).get(5, TimeUnit.SECONDS);
            Settings.file.getCategory(Diagnostics.CATEGORY).get("enabled").set(false);
            Diagnostics.configure(Settings.file);
            Diagnostics.info("disabled_event");
            writer.submit(() -> {}).get(5, TimeUnit.SECONDS);
            String second = new String(Files.readAllBytes(active), StandardCharsets.UTF_8);
            check(second.contains("matched item=minecraft:iron_ingot@0") && !second.contains("private_name")
                            && !second.contains("disabled_event"),
                    "Verbose diagnostics omit display NBT and logging can be disabled live");
        } catch (Exception e) {
            throw new AssertionError(e);
        } finally {
            Files.deleteIfExists(folder.resolve("logs/neikit.log"));
            Files.deleteIfExists(folder.resolve("logs"));
            Files.deleteIfExists(previous);
            Files.deleteIfExists(current);
            Files.deleteIfExists(folder);
        }
    }

    private static void checkSetupSuggestions() {
        java.awt.Rectangle bus = new java.awt.Rectangle(232, 97, 176, 166);
        java.awt.Rectangle popup = new java.awt.Rectangle(233, 126, 174, 106);
        check(InputHints.setupLabelY(bus, bus, 22, 360) == 56 && InputHints.setupLabelY(bus, popup, 22, 360) == 56,
                "Opening the circuit selector keeps the recommendation above the input bus title");
        bus.y = 20;
        check(InputHints.setupLabelY(bus, popup, 22, 280) == 235 && InputHints.setupLabelY(bus, popup, 22, 245) == -1,
                "A cramped layout places the label below both panels or omits it");
        ItemStack material = new ItemStack(Items.gold_ingot, 3);
        ItemStack mold = new ItemStack(Items.brick, 0, 5);
        for (int number : new int[] {0, 1, 7, 12, 13, 24}) {
            List<BookmarkItem> tree = new ArrayList<>();
            ItemStack circuit = new ItemStack(Items.dye, 0, number);
            addPullRecipe(tree, "gt.recipe.extruder", new ItemStack(Items.diamond), 5, material, circuit, mold);
            PlanSolver solver = new PlanSolver(tree, Collections.emptySet());
            ReflectionHelper.setPrivateValue(PlanSolver.class, solver, Items.dye, "programmedCircuit");
            Plan waiting = solver.calculate(new ItemStackAmount(), new ItemStackAmount());
            Plan.Step target = diamondStep(waiting);
            ItemStack ghost = new ItemStack(Items.dye, 0, 1);
            check(!target.recommends(null, true) && !target.recommends(mold, true),
                    "An empty ghost slot or unrelated item never confirms the circuit");
            for (int installed = 0; installed <= 24; installed++) {
                ghost.setItemDamage(installed);
                check(target.recommends(ghost, true) == (number == installed),
                        "A changing zero-count ghost must match the tracked circuit exactly");
            }
            check(InputHints.setupStep(waiting, Collections.emptyList(), Collections.emptyList()) == target
                    && !waiting.canPreview() && target.recommends(new ItemStack(Items.dye, 1, number), true)
                    && !target.recommends(new ItemStack(Items.dye, 1, (number + 1) % 25), true),
                    "The programmer retains the exact circuit number without an active animation");
            check(target.recommends(new ItemStack(Items.brick, 1, 5), false)
                    && !target.recommends(new ItemStack(Items.brick, 1, 4), false)
                    && target.sortInputs.size() == 1 && target.machineDemands.size() == 1 && waiting.steps.size() == 2,
                    "Only the consumed material is missing and assigned to physical slots");
            ItemStack[] inventory = new ItemStack[36];
            inventory[9] = new ItemStack(Items.brick, 1, 5);
            inventory[10] = new ItemStack(Items.dye, 1, number);
            inventory[11] = new ItemStack(Items.gold_ingot, 15);
            // Keep an unrelated incomplete branch so a fully supplied machine can be
            // checked without initializing the client-only workbench overlay registry.
            addPullRecipe(tree, "gt.recipe.macerator", new ItemStack(Items.paper), 1, new ItemStack(Items.coal));
            PlanSolver mixed = new PlanSolver(tree, Collections.emptySet());
            ReflectionHelper.setPrivateValue(PlanSolver.class, mixed, Items.dye, "programmedCircuit");
            Plan ready = mixed.calculate(Backpack.count(inventory), new ItemStackAmount());
            Plan.Step active = ready.focusedStep();
            InputHints.Backgrounds backgrounds = new InputHints.Backgrounds();
            int[] counts = new int[27];
            InputHints.order(inventory, ready.focusedBatch, counts, null, backgrounds);
            check(ready.canPreview() && active.carriedCrafts == 5 && counts[0] == 15
                    && backgrounds.colors(inventory[9], 0).isEmpty() && backgrounds.colors(inventory[10], 0).isEmpty()
                    && !backgrounds.colors(inventory[11], 0).isEmpty(),
                    "Reusable items cannot be sorted or highlighted as consumables");
            check(InputHints.setupStep(waiting, ready.focusedBatch, Collections.emptyList()) == active
                    && InputHints.setupStep(waiting, Collections.emptyList(), Collections.singletonList(ready.focusedBatch)) == active,
                    "Local machine and input bus settings override the global target");
            ItemStackAmount stock = Backpack.count(inventory);
            ItemStackAmount pulled = CraftableMaterialPull.selectRecipe(new MaterialChain(tree, Collections.emptySet()),
                    new ItemStackAmount(), stock, MachineFluids.EMPTY, null, new ItemStack[36]);
            check(pulled.size() == 1 && pulled.getOrDefault(material, 0) == 15,
                    "A complete withdrawal leaves even available molds and circuit settings in storage");
            tree.remove(3);
            tree.remove(2);
            PlanSolver compact = new PlanSolver(tree, Collections.emptySet());
            ReflectionHelper.setPrivateValue(PlanSolver.class, compact, Items.dye, "programmedCircuit");
            Plan.Step restored = diamondStep(compact.calculate(new ItemStackAmount(), new ItemStackAmount()));
            check(restored.recommends(circuit, true) && restored.recommends(mold, false)
                    && restored.machineDemands.size() == 1, "Zero-count settings survive a condensed NEI tree");
            addPullRecipe(tree, "gt.recipe.extruder", new ItemStack(Items.stick), 1,
                    new ItemStack(Items.iron_ingot), new ItemStack(Items.dye, 0, (number + 1) % 25), mold);
            tree.remove(tree.size() - 1);
            tree.remove(tree.size() - 1);
            ItemStackAmount mixedStock = ItemStackAmount.of(Arrays.asList(new ItemStack(Items.gold_ingot, 15),
                    new ItemStack(Items.iron_ingot, 3)));
            ItemStackAmount split = CraftableMaterialPull.selectRecipe(new MaterialChain(tree, Collections.emptySet()),
                    new ItemStackAmount(), mixedStock, MachineFluids.EMPTY, "gt.recipe.extruder", new ItemStack[36]);
            check(split.size() == 1 && split.getOrDefault(material, 0) == 15,
                    "Different condensed settings never combine merely because the tools are not consumed");
        }
    }

    private static void checkCoverTools() {
        check(CoverHints.isChest("cover.chest") && CoverHints.isChest("cover.chest.NORTH")
                && CoverHints.isChest("cover.chest.DOWN") && !CoverHints.isChest("cover.chest_filter.NORTH")
                && !CoverHints.isChest("mold_selector"), "Only chest covers expose the extension slots");
        check(CoverHints.chestSlot("cover_chest_items") && !CoverHints.chestSlot("player_inventory")
                && !CoverHints.chestSlot(null), "A standalone cover must not tint the player's own slots");
        for (int size : new int[] {9, 12, 15}) {
            List<BookmarkItem> tree = new ArrayList<>();
            ItemStack mold = new ItemStack(Items.brick, 0, size);
            ItemStack other = new ItemStack(Items.brick, 0, size + 1);
            addPullRecipe(tree, "gt.recipe.extruder", new ItemStack(Items.diamond), 3,
                    new ItemStack(Items.gold_ingot, 2), mold);
            Plan.Step current = diamondStep(new PlanSolver(tree, Collections.emptySet())
                    .calculate(new ItemStackAmount(), new ItemStackAmount()));
            tree.clear();
            addPullRecipe(tree, "gt.recipe.extruder", new ItemStack(Items.diamond), 1,
                    new ItemStack(Items.gold_ingot), other);
            Plan.Step next = diamondStep(new PlanSolver(tree, Collections.emptySet())
                    .calculate(new ItemStackAmount(), new ItemStackAmount()));
            ItemStack[] slots = new ItemStack[size];
            slots[0] = new ItemStack(Items.brick, 1, size + 1);
            slots[1] = new ItemStack(Items.gold_ingot, 2);
            slots[2] = new ItemStack(Items.brick, 1, size).setStackDisplayName("different NBT");
            slots[size - 1] = new ItemStack(Items.brick, 1, size);
            for (int i = 0; i < size; i++) {
                check(CoverHints.recommended(current, slots[i]) == (i == size - 1)
                        && CoverHints.recommended(next, slots[i]) == (i == 0),
                        "A cover follows the current mold, including the last slot of each tier");
            }
            slots[size - 1] = null;
            check(!CoverHints.recommended(current, slots[size - 1]) && !CoverHints.recommended(current, mold)
                    && current.machineDemands.size() == 1 && current.sortInputs.size() == 1,
                    "Removing a stored mold clears its hint without adding material demand");
        }
    }

    private static void checkInputIcons() {
        Item circuit = Items.dye;
        ItemStack mold = new ItemStack(Items.brick, 0);
        List<BookmarkItem> chain = new ArrayList<>();
        addPullRecipe(chain, "item.iron_ingot.name", new ItemStack(Items.diamond), 1,
                mold, new ItemStack(Items.gold_ingot), new ItemStack(circuit, 0, 7), mold, new ItemStack(Items.glass_bottle, 0));
        PlanSolver solver = new PlanSolver(chain, Collections.emptySet());
        ReflectionHelper.setPrivateValue(PlanSolver.class, solver, circuit, "programmedCircuit");
        Plan.Step step = diamondStep(solver.calculate(new ItemStackAmount(), new ItemStackAmount()));
        List<ItemStack> icons = step.inputIcons();
        check(icons.size() == 3 && icons.get(0).getItem() == circuit && icons.get(1).getItem() == Items.brick
                && icons.get(2).getItem() == Items.glass_bottle && step.circuitSuffix.equals("[7]"),
                "Circuits precede distinct reusable items and keep their numeric suffix: " + icons + " " + step.circuitSuffix);
        check(mold.stackSize == 0 && icons.get(1).stackSize == 1, "Icon rendering preserves zero-count ingredients");
        Settings.showReusableItems = false;
        check(step.inputIcons().size() == 1 && step.inputIcons().get(0).getItem() == circuit,
                "The display toggle applies to an existing plan and preserves its circuit");
        ItemStack gold = new ItemStack(Items.gold_ingot);
        ItemStack setting = new ItemStack(circuit, 1, 7);
        ItemStack die = new ItemStack(Items.brick);
        ItemStack lens = new ItemStack(Items.glass_bottle);
        MachineSnapshot machine = machine(orderedPort(LEFT, MachineSnapshot.ITEM, 0,
                Collections.emptyList(), Collections.emptyList()));
        List<ItemStack> inventory = Arrays.asList(gold, setting, die, lens);
        InputAllocation physical = new InputAllocation(inventory, null);
        physical.allocate(machine, LEFT, Collections.singletonList(step));
        check(physical.hints.size() == 1 && physical.hints.containsKey(gold),
                "Circuit settings, reusable molds and lenses never become physical loads");
        InputAllocation essentials = new InputAllocation(Collections.singletonList(gold), null);
        essentials.allocate(machine, LEFT, Collections.singletonList(step));
        check(essentials.hints.containsKey(gold), "Missing tools and circuit settings do not block the consumable");
        List<BookmarkItem> consumed = new ArrayList<>();
        addPullRecipe(consumed, "item.iron_ingot.name", new ItemStack(Items.diamond), 2, gold.copy(), setting.copy());
        PlanSolver paid = new PlanSolver(consumed, Collections.emptySet());
        ReflectionHelper.setPrivateValue(PlanSolver.class, paid, circuit, "programmedCircuit");
        Plan.Step paidStep = diamondStep(paid.calculate(new ItemStackAmount(), new ItemStackAmount()));
        check(paidStep.circuits.isEmpty() && paidStep.machineDemands.size() == 2,
                "A positive-count circuit stays a consumable, not a programmer setting");
        gold.stackSize = 2;
        InputAllocation shortCircuit = new InputAllocation(inventory, null);
        shortCircuit.allocate(machine, LEFT, Collections.singletonList(paidStep));
        check(shortCircuit.hints.get(setting).get(0).amount == 1 && shortCircuit.hints.get(gold).get(0).amount == 1,
                "One consumed circuit limits the suggested batch to one complete craft");
        setting.stackSize = 2;
        InputAllocation complete = new InputAllocation(inventory, null);
        complete.allocate(machine, LEFT, Collections.singletonList(paidStep));
        check(complete.hints.get(setting).get(0).amount == 2, "Consumed circuits retain their full input quantity");
        Settings.showReusableItems = true;
    }

    private static void checkInputHints() {
        ItemStack iron = new ItemStack(Items.iron_ingot, 6);
        ItemStack gold = new ItemStack(Items.gold_ingot, 2);
        ItemStack spare = new ItemStack(Items.iron_ingot, 64);
        List<BookmarkItem> tree = new ArrayList<>();
        addPullRecipe(tree, "item.iron_ingot.name", new ItemStack(Items.diamond), 2,
                new ItemStack(Items.iron_ingot, 3), new ItemStack(Items.gold_ingot));
        addPullRecipe(tree, "item.iron_ingot.name", new ItemStack(Items.stick), 1, new ItemStack(Items.emerald));
        PlanSolver solver = new PlanSolver(tree, Collections.emptySet());
        Plan.Step recipe = diamondStep(solver.calculate(ItemStackAmount.of(Collections.singletonList(iron)),
                ItemStackAmount.of(Collections.singletonList(gold))));
        List<Plan.Step> steps = Collections.singletonList(recipe);
        MachineSnapshot.Port bus = orderedPort(LEFT, MachineSnapshot.ITEM, 0, Collections.emptyList(), Collections.emptyList());
        MachineSnapshot.Port other = orderedPort(RIGHT, MachineSnapshot.ITEM, 1, Collections.singletonList(gold), Collections.emptyList());
        MachineSnapshot empty = machine(bus);
        List<ItemStack> held = Arrays.asList(iron, spare);
        InputAllocation missing = new InputAllocation(held, null);
        missing.allocate(empty, LEFT, steps);
        check(recipe.status == Plan.Status.STAGED && missing.hints.isEmpty(), "Staged gold cannot enable the iron slots");
        ItemStack few = new ItemStack(Items.iron_ingot, 5);
        InputAllocation one = new InputAllocation(Arrays.asList(few, gold), null);
        one.allocate(empty, LEFT, steps);
        check(one.hints.get(few).get(0).amount == 3 && one.hints.get(gold).get(0).amount == 1,
                "The machine offers a complete round even when the rest of the plan is short");
        InputAllocation lifted = new InputAllocation(held, gold);
        lifted.allocate(empty, LEFT, steps);
        check(lifted.hints.size() == 1 && lifted.hints.get(iron).get(0).amount == 6
                && lifted.hints.get(iron).get(0).product.getItem() == Items.diamond,
                "The cursor keeps the other input ready and only the six needed ingots are assigned");
        MachineSnapshot loaded = machine(bus, other).withOpenItems(LEFT, Collections.singletonList(new ItemStack(Items.iron_ingot, 4)));
        InputAllocation partial = new InputAllocation(held, null);
        partial.allocate(loaded, LEFT, steps);
        check(partial.hints.get(iron).get(0).amount == 2, "Two local ingots remain after crediting both buses");
        ItemStack[] backpack = new ItemStack[36];
        backpack[9] = new ItemStack(Items.iron_ingot, 10);
        int[] sizes = new int[27];
        InputHints.order(backpack, steps, sizes, Collections.singletonMap(0, partial.hints.get(iron)), null);
        check(sizes[0] == 2 && sizes[1] == 8, "Machine sort only splits out the missing two of six ingots");
        ItemStack portion = new ItemStack(Items.iron_ingot, 2);
        ItemStack surplus = new ItemStack(Items.iron_ingot, 8);
        InputAllocation split = new InputAllocation(Arrays.asList(portion, surplus), null);
        split.allocate(loaded, LEFT, steps);
        check(split.hints.containsKey(portion) && !split.hints.containsKey(surplus),
                "Only the two assigned ingots are highlighted after a machine split");
        InputAllocation removed = new InputAllocation(held, null);
        removed.allocate(loaded.withOpenItems(RIGHT, Collections.emptyList()), LEFT, steps);
        check(removed.hints.isEmpty(), "An emptied open port overrides the previous snapshot immediately");
        InputAllocation separated = new InputAllocation(held, null);
        separated.allocate(new MachineSnapshot(true, true, Collections.emptyList(), loaded.ports), LEFT, steps);
        check(separated.hints.isEmpty(), "An isolated bus cannot credit another bus's items");
        MachineSnapshot.Port me = new MachineSnapshot.Port(RIGHT, MachineSnapshot.ITEM, -1, false, true, 1, 0,
                Collections.singletonList(gold), Collections.emptyList());
        InputAllocation network = new InputAllocation(held, null);
        network.allocate(machine(bus, me), LEFT, steps);
        check(network.hints.isEmpty(), "Stocking bus network contents are excluded from window hints");
        MachineReadiness.Demand metal = new MachineReadiness.Demand(Arrays.asList(iron, gold), Collections.emptyList(), 2, 2);
        MachineReadiness.Demand exact = new MachineReadiness.Demand(Collections.singletonList(iron), Collections.emptyList(), 6, 6);
        Plan.Step flex = hintStep(Items.emerald, Arrays.asList(metal, exact), Collections.emptyList());
        InputAllocation variants = new InputAllocation(Arrays.asList(iron, gold), null);
        variants.allocate(empty, LEFT, Collections.singletonList(flex));
        check(variants.hints.get(iron).get(0).amount == 6 && variants.hints.get(gold).get(0).amount == 2
                && variants.hints.get(iron).get(0).color == variants.hints.get(gold).get(0).color,
                "A flexible input yields iron to the exact input and shares the family color");
        InputAllocation families = new InputAllocation(Arrays.asList(iron, gold, spare), null);
        families.allocate(empty, LEFT, Arrays.asList(recipe, flex));
        check(families.hints.get(iron).get(0).color != families.hints.get(spare).get(0).color
                && families.hints.get(spare).get(0).amount == 8, "Two prepared steps have distinct colors and reserve disjoint counts");
        InputAllocation overlap = new InputAllocation(Arrays.asList(iron, gold), null);
        overlap.allocate(empty, LEFT, Arrays.asList(flex, recipe));
        check(overlap.hints.get(iron).size() == 1, "Two recipes cannot both spend the same six ingots");
        InputAllocation rollback = new InputAllocation(Arrays.asList(iron, gold), null);
        Plan.Step wet = hintStep(Items.stick, Arrays.asList(exact, demand(1200, 1200, FluidRegistry.WATER)), Collections.emptyList());
        rollback.allocate(machine(bus, port(RIGHT, -1, true, stock(FluidRegistry.WATER, 1200))), LEFT, Arrays.asList(wet, recipe));
        check(rollback.hints.get(iron).get(0).product.getItem() == Items.diamond,
                "An incomplete fluid step releases its items, even when a network advertises enough water");
        ItemStack bucket = new ItemStack(Items.water_bucket);
        InputAllocation fluid = new InputAllocation(Arrays.asList(iron, bucket), null);
        fluid.allocate(machine(bus, port(RIGHT, -1, false, stock(FluidRegistry.WATER, 200))), null, Collections.singletonList(wet));
        check(fluid.hints.get(bucket).get(0).amount == 1 && fluid.hints.get(iron).get(0).amount == 6,
                "A physical bucket and a sibling tank satisfy the exact fluid amount");
        Plan.Step ordered = hintStep(Items.diamond, Arrays.asList(exact, metal), Arrays.asList(
                new MachineReadiness.OrderedInput(0, iron, Collections.singletonList(iron)),
                new MachineReadiness.OrderedInput(1, gold, Collections.singletonList(gold))));
        InputAllocation line = new InputAllocation(Arrays.asList(iron, gold), null);
        line.allocate(orderedMachine(bus, other), LEFT, Collections.singletonList(ordered));
        check(line.hints.size() == 1 && line.hints.containsKey(iron), "An assembly bus only requests its own indexed material");
        InputAllocation shortLine = new InputAllocation(held, null);
        shortLine.allocate(orderedMachine(bus, me), LEFT, Collections.singletonList(ordered));
        check(shortLine.hints.isEmpty(), "An ordered input cannot be backed by ME storage");
        InputAllocation shared = new InputAllocation(Collections.singletonList(spare), null);
        Plan.Step second = hintStep(Items.stick, Collections.singletonList(exact), Collections.emptyList());
        shared.allocate(empty, LEFT, Arrays.asList(flex, second));
        check(shared.hints.get(spare).size() == 2 && shared.hints.get(spare).get(0).amount == 8
                && shared.hints.get(spare).get(1).amount == 6, "A shared stack exposes each product's own input count");
        shared.allocate(empty, LEFT, Collections.singletonList(second));
        check(shared.hints.get(spare).size() == 2, "A second controller on one shared hatch cannot duplicate a step");
        ItemStack mold = new ItemStack(Items.glass_bottle);
        MachineReadiness.Demand reusable = new MachineReadiness.Demand(Collections.singletonList(mold), Collections.emptyList(), 0, 0);
        Plan.Step molded = hintStep(Items.stick, Arrays.asList(exact, reusable), Collections.emptyList());
        InputAllocation noMold = new InputAllocation(held, null);
        noMold.allocate(empty, LEFT, Collections.singletonList(molded));
        check(noMold.hints.size() == 1 && noMold.hints.containsKey(iron), "A missing mold does not block the iron");
        InputAllocation molding = new InputAllocation(Arrays.asList(iron, mold), null);
        molding.allocate(empty, LEFT, Collections.singletonList(molded));
        check(molding.hints.size() == 1 && !molding.hints.containsKey(mold), "A reusable mold is informational only");
        InputAllocation inMachine = new InputAllocation(Arrays.asList(iron, mold), null);
        inMachine.allocate(empty.withOpenItems(LEFT, Collections.singletonList(mold.copy())), LEFT, Collections.singletonList(molded));
        check(inMachine.hints.size() == 1 && inMachine.hints.containsKey(iron), "An installed mold needs no second copy");
        InputAllocation toolOnly = new InputAllocation(Collections.singletonList(mold), null);
        toolOnly.allocate(empty, LEFT, Collections.singletonList(molded));
        check(toolOnly.hints.isEmpty(), "A tool is suggested only when the consumables are ready");
        ItemStack zero = new ItemStack(Items.glass_bottle, 0);
        Plan.Step orderedTool = hintStep(Items.stick, Arrays.asList(exact, reusable), Arrays.asList(
                new MachineReadiness.OrderedInput(0, iron, Collections.singletonList(iron)),
                new MachineReadiness.OrderedInput(1, zero, Collections.singletonList(zero))));
        InputAllocation firstBus = new InputAllocation(held, null);
        firstBus.allocate(orderedMachine(bus), LEFT, Collections.singletonList(orderedTool));
        check(firstBus.hints.containsKey(iron) && MachineReadiness.evaluate(orderedTool,
                orderedMachine(bus).withOpenItems(LEFT, Collections.singletonList(iron))).status == Plan.Status.READY,
                "An optional ordered tool requires neither stock nor an extra input bus");
        InputAllocation toolBus = new InputAllocation(Arrays.asList(iron, mold), null);
        toolBus.allocate(orderedMachine(bus, other).withOpenItems(RIGHT, Collections.emptyList()), RIGHT,
                Collections.singletonList(orderedTool));
        check(toolBus.hints.isEmpty(), "An ordered tool never becomes an input bus load");
    }

    private static Plan.Step hintStep(Item product, List<MachineReadiness.Demand> demands,
            List<MachineReadiness.OrderedInput> ordered) {
        return new Plan.Step(Plan.Status.WAITING, 1, "", "", Collections.emptyList(), Collections.emptyList(),
                Collections.singletonList(new Plan.Product(new ItemStack(product), 1, false)), demands, ordered);
    }

    private static Plan.Step diamondStep(Plan plan) {
        return plan.steps.stream().filter(step -> step.items.get(0).icon.getItem() == Items.diamond).findFirst().get();
    }

    private static void addPullRecipe(List<BookmarkItem> chain, ItemStack output, long count, ItemStack... inputs) {
        addPullRecipe(chain, "crafting", output, count, inputs);
    }

    static void addPullRecipe(List<BookmarkItem> chain, String handler, ItemStack output, long count,
            ItemStack... inputs) {
        RecipeId recipe = RecipeId.of(output, handler, Arrays.asList(inputs));
        chain.add(BookmarkItem.builder(0, output).recipeId(recipe).type(BookmarkItemType.RESULT)
                .factor(StackInfo.getAmount(output)).multiplier(count)
                .permutations(BookmarkItem.Builder.generatePermutations(output)).build());
        for (ItemStack input : inputs) {
            chain.add(BookmarkItem.builder(0, input).recipeId(recipe).type(BookmarkItemType.INGREDIENT)
                    .factor(StackInfo.getAmount(input)).permutations(BookmarkItem.Builder.generatePermutations(input)).build());
        }
    }

    private static void checkCombinedInputs() {
        ItemStack iron = new ItemStack(Items.iron_ingot, 2);
        MachineReadiness.Demand item = new MachineReadiness.Demand(Collections.singletonList(iron),
                Collections.emptyList(), 2, 2);
        MachineReadiness.Demand fluid = demand(1000, 1000, A);
        List<MachineSnapshot.Port> empty = Arrays.asList(
                directDualPort(LEFT, Collections.emptyList(), Collections.emptyList()),
                port(RIGHT, -1, false));
        MachineReadiness.Result both = MachineReadiness.evaluate(step(item, fluid),
                new MachineSnapshot(true, false, Collections.emptyList(), empty));
        check(both.routes.equals(Collections.singletonMap(LEFT, MachineSnapshot.BOTH)),
                "An empty dual hatch routes both materials to its single position");
        MachineSnapshot.Port filled = directDualPort(LEFT, Collections.singletonList(iron), Collections.singletonList(stock(A, 1000)));
        check(MachineReadiness.evaluate(step(item, fluid), machine(filled)).status == Plan.Status.READY,
                "A dual hatch supplies both kinds of material to its own recipe group");
        MachineSnapshot.Port partial = directDualPort(LEFT, Collections.singletonList(iron), Collections.emptyList());
        check(MachineReadiness.evaluate(step(item, fluid), machine(partial)).routes.equals(
                Collections.singletonMap(LEFT, MachineSnapshot.FLUID)), "A partially stocked dual hatch asks for the missing material only");
        check(MachineReadiness.evaluate(step(item, fluid), machine(partial, port(RIGHT, -1, false, stock(A, 1000))))
                .status == Plan.Status.WAITING, "An independent dual hatch cannot borrow fluid from a different group");
        MachineSnapshot.Port pattern = new MachineSnapshot.Port(LEFT, MachineSnapshot.BOTH, -1, true,
                Collections.emptyList(), Collections.emptyList());
        check(MachineReadiness.evaluate(step(item, fluid), machine(pattern)).routes.isEmpty(),
                "An AE pattern buffer does not offer a manual fill target");

        MachineSnapshot.Port bus = new MachineSnapshot.Port(LEFT, MachineSnapshot.ITEM, -1, false, false, 0, 0,
                Collections.emptyList(), Collections.emptyList());
        MachineSnapshot.Port delegate = orderedPort(LEFT, MachineSnapshot.FLUID, 0, Collections.emptyList(), Collections.emptyList());
        Plan.Step ordered = new Plan.Step(Plan.Status.WAITING, 1, "", "", Collections.emptyList(),
                Collections.emptyList(), Collections.emptyList(),
                Arrays.asList(item, fluid), Arrays.asList(new MachineReadiness.OrderedInput(0, iron, Collections.singletonList(iron)),
                        new MachineReadiness.OrderedInput(0, stock(A, 1000))));
        check(MachineReadiness.evaluate(ordered, orderedMachine(bus, delegate)).routes.equals(
                Collections.singletonMap(LEFT, MachineSnapshot.BOTH)), "Separate ordered roles at one position share a single route");
    }

    private static void checkInputFocus() {
        ChunkPosition casing = new ChunkPosition(5, 64, -7);
        ChunkPosition gap = new ChunkPosition(6, 64, -7);
        ChunkPosition spareHatch = new ChunkPosition(7, 64, -7);
        MachineSnapshot snapshot = new MachineSnapshot(true, false, Arrays.asList(LEFT, casing, RIGHT),
                Arrays.asList(directDualPort(RIGHT, Collections.emptyList(), Collections.emptyList()), port(spareHatch, -1, false)));
        MachineTracker.Marker marker = new MachineTracker.Marker(LEFT, null, Collections.emptyList(), Collections.emptyList(),
                Collections.emptyList(), snapshot, new MachineShape(LEFT, snapshot.structure),
                Collections.singletonMap(RIGHT, MachineSnapshot.ITEM), -1);
        check(marker.ownsInputBlock(LEFT) && marker.ownsInputBlock(casing) && marker.ownsInputBlock(RIGHT),
                "Aiming at any physical structure member can reveal its inputs");
        check(!marker.ownsInputBlock(gap) && marker.ownsInputBlock(spareHatch),
                "A structure gap cannot activate hints and a registered hatch can identify its machine");
        MachineTracker.InputMarker input = new MachineTracker.InputMarker(RIGHT);
        input.add(marker, MachineSnapshot.ITEM);
        check("combined_item".equals(input.labelKey(MachineSnapshot.ITEM))
                && "combined_fluid".equals(input.labelKey(MachineSnapshot.FLUID))
                && "both".equals(input.labelKey(MachineSnapshot.BOTH)),
                "Combined labels retain port identity and reflect the material still needed");

        MachineSnapshot split = machine(new MachineSnapshot.Port(RIGHT, MachineSnapshot.ITEM, -1, false,
                Collections.emptyList(), Collections.emptyList()), port(RIGHT, -1, false));
        MachineTracker.Marker assembly = new MachineTracker.Marker(LEFT, null, Collections.emptyList(), Collections.emptyList(),
                Collections.emptyList(), split, new MachineShape(LEFT, Collections.emptyList()),
                Collections.singletonMap(RIGHT, MachineSnapshot.FLUID), -1);
        MachineTracker.InputMarker splitInput = new MachineTracker.InputMarker(RIGHT);
        splitInput.add(assembly, MachineSnapshot.FLUID);
        check(assembly.ownsInputBlock(RIGHT) && "combined_fluid".equals(splitInput.labelKey(MachineSnapshot.FLUID)),
                "An assembly with split roles retains the same physical target and combined label");
    }

    private static MachineSnapshot.Port directDualPort(ChunkPosition pos, List<ItemStack> items, List<FluidStack> fluids) {
        return new MachineSnapshot.Port(pos, MachineSnapshot.BOTH, -1, true, false, MachineSnapshot.DIRECT_DUAL_INPUT, 2,
                items, fluids);
    }

    private static void checkSilhouettes() {
        MachineSilhouette projector = new MachineSilhouette();
        float[] orthographic = {
                0.2F, 0, 0, 0,
                0, 0.2F, 0, 0,
                0, 0, 0.2F, 0,
                0, 0, 0, 1
        };
        List<ChunkPosition> ring = new ArrayList<>();
        for (int x = -2; x <= 2; x++) {
            for (int y = -2; y <= 2; y++) {
                if (Math.abs(x) == 2 || Math.abs(y) == 2) {
                    ring.add(new ChunkPosition(x, y, 0));
                }
            }
        }
        ring.add(new ChunkPosition(0, 0, 0));
        MachineShape hollow = new MachineShape(ring.get(0), ring);
        Path2D.Double front = projector.outline(hollow, orthographic, 0, 0, 0);
        check(countContours(front) == 1 && front.contains(-0.1, -0.1), "An enclosed aperture and its interior island leave no outline");

        float[] sideways = {
                0, 0, -0.2F, 0,
                0, 0.2F, 0, 0,
                0.2F, 0, 0, 0,
                0, 0, 0, 1
        };
        Path2D.Double side = projector.outline(hollow, sideways, 0, 0, 0);
        check(countContours(side) == 1 && side.getBounds2D().getWidth() < front.getBounds2D().getWidth() / 4,
                "Rotating the camera changes the silhouette");

        ChunkPosition origin = new ChunkPosition(0, 0, 0);
        MachineShape elbow = new MachineShape(origin, Arrays.asList(origin, new ChunkPosition(0, 1, 0), new ChunkPosition(1, 0, 0)));
        Path2D.Double concave = projector.outline(elbow, orthographic, 0, 0, 0);
        check(countContours(concave) == 1 && concave.contains(0.3, 0.1) && !concave.contains(0.3, 0.3),
                "A notch open to the exterior keeps its concave boundary");
        List<ChunkPosition> detached = Arrays.asList(origin, new ChunkPosition(2, 0, 0));
        check(countContours(projector.outline(new MachineShape(origin, detached), orthographic, 0, 0, 0)) == 2,
                "Detached visible components get separate outer contours");

        float near = 0.1F, far = 100;
        float[] perspective = {
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, -(far + near) / (far - near), -1,
                0, 0, -2 * far * near / (far - near), 0
        };
        ChunkPosition nearBlock = new ChunkPosition(0, 0, -5), farBlock = new ChunkPosition(0, 0, -8);
        Path2D.Double occluded = projector.outline(new MachineShape(nearBlock, Arrays.asList(nearBlock, farBlock)),
                perspective, 0.5, 0.5, 0);
        check(countContours(occluded) == 1 && Math.abs(occluded.getBounds2D().getWidth() - 0.25) < 1e-7,
                "A rear component covered by a nearer one contributes no line");
        Path2D.Double close = projector.outline(new MachineShape(origin, Collections.singletonList(origin)),
                perspective, 0.5, 0.5, 0.5);
        check(countContours(close) == 1 && close.contains(-1, -1, 2, 2) && close.getBounds2D().getWidth() < 11,
                "Near-plane intersections stay finite and do not draw fake borders at viewport edges");
        check(countContours(projector.outline(new MachineShape(origin, Collections.singletonList(origin)),
                perspective, 0.5, 0.5, -0.5)) == 0, "Geometry behind the camera contributes no outline");
    }

    private static int countContours(Path2D path) {
        int count = 0;
        double[] point = new double[2];
        for (PathIterator it = path.getPathIterator(null); !it.isDone(); it.next()) {
            if (it.currentSegment(point) == PathIterator.SEG_CLOSE) {
                count++;
            }
        }
        return count;
    }

    private static void checkOrderedInputs() {
        ItemStack iron = new ItemStack(Items.iron_ingot, 2);
        List<ItemStack> alternatives = Collections.singletonList(iron);
        List<MachineReadiness.OrderedInput> inputs = Arrays.asList(
                new MachineReadiness.OrderedInput(0, iron, alternatives),
                new MachineReadiness.OrderedInput(1, iron, alternatives), new MachineReadiness.OrderedInput(0, stock(B, 400)),
                new MachineReadiness.OrderedInput(1, stock(A, 600)));
        List<MachineReadiness.Demand> demands = Arrays.asList(demand(600, 600, A), demand(400, 400, B),
                new MachineReadiness.Demand(alternatives, Collections.emptyList(), 4, 4));
        Plan.Step step = new Plan.Step(Plan.Status.WAITING, 1, "", "", Collections.emptyList(), Collections.emptyList(),
                Collections.emptyList(), demands, inputs);
        ChunkPosition fluidA = new ChunkPosition(0, 64, 2), fluidB = new ChunkPosition(0, 64, 3);
        MachineSnapshot.Port ironLeft = orderedPort(LEFT, MachineSnapshot.ITEM, 0, alternatives, Collections.emptyList());
        MachineSnapshot.Port ironRight = orderedPort(RIGHT, MachineSnapshot.ITEM, 1, alternatives, Collections.emptyList());
        MachineSnapshot.Port fluidFirst = orderedPort(fluidB, MachineSnapshot.FLUID, 0, Collections.emptyList(),
                Collections.singletonList(stock(B, 400)));
        MachineSnapshot.Port fluidSecond = orderedPort(fluidA, MachineSnapshot.FLUID, 1, Collections.emptyList(),
                Collections.singletonList(stock(A, 600)));
        MachineSnapshot.Port emptyRight = orderedPort(RIGHT, MachineSnapshot.ITEM, 1, Collections.emptyList(), Collections.emptyList());
        MachineSnapshot.Port emptyFirst = orderedPort(fluidB, MachineSnapshot.FLUID, 0, Collections.emptyList(), Collections.emptyList());
        MachineReadiness.Result missing = MachineReadiness.evaluate(step, orderedMachine(ironLeft, emptyRight, emptyFirst, fluidSecond));
        check(missing.status == Plan.Status.WAITING && missing.routes.keySet().containsAll(Arrays.asList(RIGHT, fluidB))
                && missing.routes.size() == 2, "Native item and fluid order identifies the two empty ports");
        check(MachineReadiness.evaluate(step, orderedMachine(ironLeft, ironRight, fluidFirst, fluidSecond)).status == Plan.Status.READY,
                "Two copies of an ingredient require stock in two fixed busses");
        check(MachineReadiness.evaluate(step, orderedMachine(ironLeft, ironRight, fluidFirst)).status == Plan.Status.WAITING,
                "A missing ordered input hatch prevents readiness");

        MachineSnapshot.Port unrelated = new MachineSnapshot.Port(LEFT, MachineSnapshot.FLUID, -1, true,
                Collections.emptyList(), Collections.singletonList(stock(B, 400)));
        MachineSnapshot.Port compatible = new MachineSnapshot.Port(LEFT, MachineSnapshot.FLUID, -1, true,
                Collections.emptyList(), Collections.singletonList(stock(A, 600)));
        check(MachineReadiness.evaluate(step(demand(600, 600, A)), machine(unrelated, compatible)).status == Plan.Status.READY,
                "A later pattern buffer can cover a shortage");
        check(MachineReadiness.evaluate(step(demand(600, 600, A), demand(400, 400, B)), machine(unrelated, compatible))
                .status == Plan.Status.WAITING, "Independent pattern buffers cannot pool their stock");
    }

    private static MachineSnapshot orderedMachine(MachineSnapshot.Port... ports) {
        return new MachineSnapshot(true, false, true, Collections.emptyList(), Arrays.asList(ports));
    }

    private static MachineSnapshot.Port orderedPort(ChunkPosition pos, int kind, int index, List<ItemStack> items,
            List<FluidStack> fluids) {
        return new MachineSnapshot.Port(pos, kind, -1, false, false, index, 1, items, fluids);
    }

    private static void checkProcessing() {
        check(MachineSnapshot.Process.progress(false, 7, 10) < 0
                && MachineSnapshot.Process.progress(true, -5, 10) < 0
                && MachineSnapshot.Process.progress(true, 0, 0) < 0
                && MachineSnapshot.Process.progress(true, 10, 10) < 0,
                "Idle, stalled, and completed jobs cannot keep a running marker");
        check(MachineSnapshot.Process.progress(true, 0, 10) == 0
                && MachineSnapshot.Process.progress(true, Integer.MAX_VALUE - 1, Integer.MAX_VALUE) == 99,
                "A starting or very long process stays within 0 to 99 percent");
        ItemStack output = new ItemStack(Items.dye, 384, 2);
        output.setStackDisplayName("batch A");
        MachineSnapshot.Process job = new MachineSnapshot.Process(42, Collections.singletonList(output),
                Collections.singletonList(stock(FluidRegistry.WATER, 250)));
        MachineSnapshot active = new MachineSnapshot(true, false, false, 37, Collections.singletonList(LEFT),
                Collections.emptyList(), job);
        MachineSnapshot idle = new MachineSnapshot(true, false, false, 37, Collections.singletonList(LEFT),
                Collections.emptyList());
        MachineSnapshot updated = new MachineSnapshot(true, false, false, 37, Collections.singletonList(LEFT),
                Collections.emptyList(), new MachineSnapshot.Process(43, job.items, job.fluids));
        check(!idle.sameContents(active) && !active.sameContents(idle) && !active.sameContents(updated),
                "Process changes invalidate an otherwise identical machine snapshot");
        MachineProbeNetwork.Reply reply = new MachineProbeNetwork.Reply(3, 15, LEFT, active);
        ByteBuf bytes = io.netty.buffer.Unpooled.buffer();
        try {
            reply.toBytes(bytes);
            MachineProbeNetwork.Reply decoded = new MachineProbeNetwork.Reply();
            decoded.fromBytes(bytes);
            check(!bytes.isReadable() && decoded.snapshot.sameContents(active)
                    && decoded.snapshot.withStructure(active.structure).process.percent == 42
                    && decoded.snapshot.withOpenItems(LEFT, Collections.emptyList()).process.percent == 42,
                    "Large parallel outputs and progress survive the network and structure cache");
        } finally {
            bytes.release();
        }
        ItemStack target = output.copy();
        target.stackSize = 1;
        Plan.Step step = new Plan.Step(new Plan.Product(target, 1, false));
        step.recipeId = RecipeId.of(target, "gt.recipe.wiremill", Collections.singletonList(new ItemStack(Items.iron_ingot)));
        check(MachineTracker.processing(active, step) == 42 && MachineTracker.processing(idle, step) < 0
                && MachineTracker.processing(null, step) < 0, "Match the pending product independent of parallel count");
        ItemStack wrong = target.copy();
        wrong.setStackDisplayName("batch B");
        check(MachineTracker.processing(active, new Plan.Step(new Plan.Product(wrong, 1, false))) < 0,
                "A different item tag cannot claim the task");
        Plan.Step water = new Plan.Step(new Plan.Product(ItemFluidDisplay.createStack(FluidRegistry.WATER, 1000), 1, false));
        Plan.Step lava = new Plan.Step(new Plan.Product(ItemFluidDisplay.createStack(FluidRegistry.LAVA, 250), 1, false));
        check(MachineTracker.processing(active, water) == 42 && MachineTracker.processing(active, lava) < 0,
                "Fluid identity, not tank quantity, selects a running machine");
        List<Plan.Step> steps = Collections.singletonList(step);
        translationsForTests().put("neikit.machine.processing", "Processing %s%%");
        MachineTracker.Marker candidate = new MachineTracker.Marker(LEFT, null, steps);
        MachineTracker.Marker marker = MachineTracker.resolve(candidate, active, null);
        check(marker.progress == 42 && marker.progressLabel.equals("Processing 42%")
                && marker.location.equals("X 4  Y 64  Z -7") && marker.inputs.isEmpty(),
                "A running world marker shows progress and controller coordinates, not input arrows");
        MachineTracker.Marker next = MachineTracker.resolve(candidate, updated, marker);
        check(next.progress == 43 && next.shape == marker.shape && next.steps == marker.steps,
                "Advancing a job reuses the existing machine shape and recipe layout");
        MachineTracker.Marker done = MachineTracker.resolve(candidate, idle, next);
        check(done.progress < 0 && done.location.isEmpty() && done.progressLabel.isEmpty(),
                "Completion clears the processing label at the same position");
        Plan emptyBag = new Plan(steps, Collections.emptyList(), false, steps, null, Collections.emptyList());
        Plan selected = new Plan(steps, Collections.emptyList(), false, steps, step.recipeId, steps);
        check(MachineTracker.trackingStep(emptyBag, step) == step && MachineTracker.trackingStep(emptyBag, null) == null
                && MachineTracker.trackingStep(Plan.COMPLETE, step) == null
                && MachineTracker.trackingStep(selected, water) == step,
                "Retain only the previous tracked recipe until the player selects another or finishes");
        Settings.processingMarkers = false;
        check(MachineTracker.processing(active, step) < 0 && MachineTracker.trackingStep(emptyBag, step) == null,
                "Turning off processing markers restores regular machine selection");
        Settings.processingMarkers = true;
    }

    private static void checkPacket() {
        MachineSnapshot original = new MachineSnapshot(true, false, true, 42, Arrays.asList(LEFT, RIGHT),
                Arrays.asList(port(RIGHT, 3, true, stock(A, 250000000)),
                        directDualPort(LEFT, Collections.emptyList(), Collections.emptyList())));
        MachineProbeNetwork network = new MachineProbeNetwork(false);
        FMLProxyPacket watch = (FMLProxyPacket) network.windows.getPacketFrom(new MachineProbeNetwork.Watch(18, 937));
        ByteBuf request = watch.payload();
        try {
            check(MachineProbeNetwork.WINDOW_CHANNEL.equals(watch.channel()) && request.readUnsignedByte() == 0,
                    "Window subscriptions have a distinct channel");
            MachineProbeNetwork.Watch decoded = new MachineProbeNetwork.Watch();
            decoded.fromBytes(request);
            check(decoded.window == 18 && decoded.sequence == 937 && !request.isReadable(),
                    "Window updates are scoped to one container session");
        } finally {
            request.release();
        }
        FMLProxyPacket packet = (FMLProxyPacket) network.channel.getPacketFrom(
                new MachineProbeNetwork.Reply(-7, 113, LEFT, original));
        ByteBuf bytes = packet.payload();
        try {
            check(MachineProbeNetwork.CHANNEL.equals(packet.channel()) && bytes.readUnsignedByte() == 1,
                    "The common network setup registers the reply encoder without a client");
            MachineProbeNetwork.Reply read = new MachineProbeNetwork.Reply();
            read.fromBytes(bytes);
            check(read.dimension == -7 && read.sequence == 113 && LEFT.equals(read.pos)
                    && original.sameContents(read.snapshot) && original.structure.equals(read.snapshot.structure)
                    && !bytes.isReadable(), "Packet preserves inventory, structure and origin");
        } finally {
            bytes.release();
        }
    }

    private static Plan.Step step(MachineReadiness.Demand... inputs) {
        return new Plan.Step(Plan.Status.WAITING, 1, "", "", Collections.emptyList(), Collections.emptyList(),
                Collections.emptyList(), Arrays.asList(inputs), Collections.emptyList());
    }

    private static MachineReadiness.Demand demand(long requested, long shortage, Fluid... types) {
        List<FluidStack> choices = new ArrayList<>();
        for (Fluid fluid : types) {
            choices.add(stock(fluid, 1));
        }
        return new MachineReadiness.Demand(Collections.emptyList(), choices, requested, shortage);
    }

    private static MachineSnapshot machine(MachineSnapshot.Port... ports) {
        return new MachineSnapshot(true, false, Collections.emptyList(), Arrays.asList(ports));
    }

    private static MachineSnapshot.Port port(ChunkPosition pos, int color, boolean networked, FluidStack... fluids) {
        return new MachineSnapshot.Port(pos, MachineSnapshot.FLUID, color, false, networked, -1, 1,
                Collections.emptyList(), Arrays.asList(fluids));
    }

    private static Fluid fluid(String name) {
        Fluid fluid = new Fluid(name);
        FluidRegistry.registerFluid(fluid);
        return fluid;
    }

    private static FluidStack stock(Fluid fluid, int amount) {
        return new FluidStack(fluid, amount);
    }

    static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
        checks++;
    }
}
