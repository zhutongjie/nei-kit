package cr.chromapie.neikit;

import static cr.chromapie.neikit.MachineMarkerChecks.addPullRecipe;
import static cr.chromapie.neikit.MachineMarkerChecks.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.world.ChunkPosition;

import codechicken.nei.ItemStackAmount;
import codechicken.nei.bookmark.BookmarkItem;
import cr.chromapie.neikit.preparation.PreparationLayoutChecks;

/** Exercise the planner, physical input allocation, wire format, server reorder and client tints together. */
final class RecipeMatrixChecks {
    private static final ChunkPosition BUS = new ChunkPosition(0, 0, 0);

    static void run(Map<String, String> translations) throws IOException {
        // CI is reproducible. Set a different seed locally to explore new inventory layouts.
        long seed = Long.parseLong(System.getenv().getOrDefault("NEIKIT_TEST_SEED", "71803"));
        System.out.println("Recipe matrix seed " + seed);
        Random random = new Random(seed);
        int scenarios = 0;
        String path = System.getenv("NEIKIT_QUANTITIES");
        // Optional local fixtures: handler, planned rounds, positive item counts, -(tool metadata + 1).
        if (path != null) for (String row : Files.readAllLines(Paths.get(path))) {
            String[] fields = row.split(" ");
            translations.put(fields[0], fields[0] + " test");
            int[] units = Arrays.stream(fields).skip(2).mapToInt(Integer::parseInt).toArray();
            for (int i = 0; i < 3; i++) {
                exercise(random, fields[0], Integer.parseInt(fields[1]), units, i);
                scenarios++;
            }
        }
        for (int i = 0; i < 120; i++) {
            int[] units = random.ints(1 + random.nextInt(6), 1, 13).toArray();
            exercise(random, "item.iron_ingot.name", 1 + random.nextInt(20), units, i % 3);
            scenarios++;
        }
        String[] machines = { "gt.recipe.metalbender", "gt.recipe.wiremill", "gt.recipe.macerator",
                "gtnl.recipe.steam_manufacturer", "gt.recipe.extruder" };
        for (String machine : machines) translations.put(machine, machine + " test");
        for (int i = 0; i < 60; i++) {
            grouped(random, machines[i % machines.length], machines[(i + 1) % machines.length], 2 + i / 12, i % 3);
            scenarios++;
        }
        for (int i = 0; i < 40; i++) {
            shared(random, machines[i % machines.length], i % 2);
            scenarios++;
        }
        for (int i = 0; i < 60; i++) {
            alternatives(random);
            installedStock(random, machines[i % machines.length]);
            scenarios += 2;
        }
        System.out.println(scenarios + " variable recipe scenarios passed");
    }

    private static void alternatives(Random random) {
        int flexible = 1 + random.nextInt(10);
        int strict = flexible + random.nextInt(6);
        int rounds = 1 + random.nextInt(3);
        int spare = 1 + random.nextInt(16);
        ItemStack[] slots = new ItemStack[36];
        slots[0] = new ItemStack(Items.iron_ingot, strict * rounds);
        slots[9] = slots[0].copy();
        slots[10] = new ItemStack(Items.gold_ingot, flexible * rounds + spare);
        List<List<ItemStack>> inputs = Arrays.asList(
                Arrays.asList(new ItemStack(Items.iron_ingot, flexible), new ItemStack(Items.gold_ingot, flexible)),
                Collections.singletonList(new ItemStack(Items.iron_ingot, strict)));
        Plan.Step step = new Plan.Step(Plan.Status.READY, rounds, "press", "", Collections.emptyList(),
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                inputs, 0xFF112233);
        step.carriedCrafts = rounds;
        List<Plan.Step> steps = Collections.singletonList(step);
        int[] counts = new int[27];
        for (int repeat = 0; repeat < 2; repeat++) {
            List<Integer> order = InputHints.order(slots, steps, counts);
            check(PreparationLayoutChecks.sortBackpack(slots, order, counts), "Alternative material split is valid");
            check(slots[9].getItem() == Items.gold_ingot && slots[9].stackSize == flexible * rounds
                    && slots[10].getItem() == Items.iron_ingot && slots[10].stackSize == strict * rounds
                    && slots[11].getItem() == Items.gold_ingot && slots[11].stackSize == spare,
                    "Reserve the only strict input before splitting alternatives");
            InputHints.Backgrounds colors = new InputHints.Backgrounds();
            InputHints.order(slots, steps, counts, null, colors);
            check(colors.colors(slots[0], 0).isEmpty() && !colors.colors(slots[9], 0).isEmpty()
                    && !colors.colors(slots[10], 0).isEmpty() && colors.colors(slots[11], 0).isEmpty(),
                    "Alternative assignment uses the backpack before hotbar and excludes surplus");
        }
    }

    private static void installedStock(Random random, String handler) {
        int unit = 1 + random.nextInt(12), rounds = 1 + random.nextInt(23);
        int loaded = random.nextInt(47), held = random.nextInt(13), count = 1 + random.nextInt(64);
        ItemStack carried = new ItemStack(Items.iron_ingot, count);
        ItemStack cursor = held == 0 ? null : new ItemStack(Items.iron_ingot, held);
        List<ItemStack> stock = loaded == 0 ? Collections.emptyList()
                : Collections.singletonList(new ItemStack(Items.iron_ingot, loaded));
        MachineSnapshot.Port port = new MachineSnapshot.Port(BUS, MachineSnapshot.ITEM, -1, false,
                stock, Collections.emptyList());
        MachineSnapshot machine = new MachineSnapshot(true, false, Collections.emptyList(), Collections.singletonList(port));
        MachineReadiness.Demand demand = new MachineReadiness.Demand(Collections.singletonList(carried),
                Collections.emptyList(), unit * rounds, 0);
        Plan.Step step = new Plan.Step(Plan.Status.READY, rounds, handler, handler, Collections.emptyList(),
                Collections.emptyList(), Collections.singletonList(new Plan.Product(new ItemStack(Items.paper), rounds, false)),
                Collections.singletonList(demand), Collections.emptyList());
        InputAllocation allocation = new InputAllocation(Collections.singletonList(carried), cursor);
        allocation.allocate(machine, BUS, Collections.singletonList(step));
        int possible = Math.min(rounds, (count + loaded + held) / unit);
        int load = Math.max(0, unit * possible - loaded - held);
        check(allocation.assigned(step) == (possible > 0), handler + " whole rounds with installed material");
        check(load == 0 ? allocation.hints.isEmpty() : allocation.hints.size() == 1
                && allocation.hints.containsKey(carried) && allocation.hints.get(carried).get(0).amount == load,
                handler + " deduct machine and cursor before highlighting carried stacks");
    }

    // Two valid recipes compete for the same material, spread across multiple stacks.
    private static void shared(Random random, String handler, int selected) {
        List<BookmarkItem> tree = new ArrayList<>();
        int[] rounds = { 9 + random.nextInt(7), 10 + random.nextInt(6) };
        int[] units = { 8 + random.nextInt(4), 7 + random.nextInt(5) };
        for (int i = 0; i < 2; i++) {
            addPullRecipe(tree, handler, new ItemStack(Items.dye, 1, 8 + i), rounds[i],
                    new ItemStack(Items.iron_ingot, units[i]), new ItemStack(Items.dye, 1, i));
        }
        addPullRecipe(tree, handler, new ItemStack(Items.diamond), 1, new ItemStack(Items.emerald));
        int demand = units[selected] * rounds[selected];
        int total = Math.max(demand, units[1 - selected] * rounds[1 - selected]) + 1 + random.nextInt(24);
        List<ItemStack> stacks = new ArrayList<>();
        for (int left = total; left > 0;) {
            int count = Math.min(left, 20 + random.nextInt(45));
            stacks.add(new ItemStack(Items.iron_ingot, count));
            left -= count;
        }
        for (int i = 0; i < 2; i++) stacks.add(new ItemStack(Items.dye, rounds[i] + 3, i));
        Collections.shuffle(stacks, random);
        ItemStack[] inventory = new ItemStack[36];
        for (int i = 0; i < stacks.size(); i++) inventory[9 + i] = stacks.get(i);
        Plan plan = new PlanSolver(tree, Collections.emptySet()).calculate(ItemStackAmount.of(stacks),
                new ItemStackAmount(), tree.get(3 * selected).recipeId);
        String context = handler + " shared input " + total + " need " + demand;
        check(plan.focusedBatch.size() == 1 && plan.focusedStep().items.get(0).icon.getItemDamage() == 8 + selected,
                context + " selected recipe only");
        int[] counts = new int[27];
        List<Integer> order = InputHints.order(inventory, plan.focusedBatch, counts);
        check(PreparationLayoutChecks.sortBackpack(inventory, order, counts), context + " split");
        InputHints.Backgrounds colors = new InputHints.Backgrounds();
        InputHints.order(inventory, plan.focusedBatch, counts, null, colors);
        int marked = 0, spare = 0, secondary = 0;
        boolean reachedSurplus = false;
        for (ItemStack stack : inventory) {
            if (stack == null) continue;
            boolean lit = !colors.colors(stack, 0).isEmpty();
            if (!lit) reachedSurplus = true;
            check(!lit || !reachedSurplus, context + " all loads precede surplus");
            if (stack.getItem() == Items.iron_ingot) {
                if (lit) marked += stack.stackSize;
                else spare += stack.stackSize;
            } else if (lit) {
                check(stack.getItemDamage() == selected, context + " different product must not be marked");
                secondary += stack.stackSize;
            }
        }
        check(marked == demand && spare == total - demand && secondary == rounds[selected], context + " exact split");
    }

    private static void grouped(Random random, String handler, String different, int size, int mode) {
        int setting = mode == 0 ? -1 : mode == 1 ? random.nextInt(25) : 30000 + random.nextInt(1000);
        String context = handler + " setting " + setting + " products " + size;
        List<BookmarkItem> tree = new ArrayList<>();
        List<ItemStack> supplies = new ArrayList<>();
        ItemStack[] inventory = new ItemStack[36];
        int[] required = new int[size + 2];
        int[] positions = random.ints(9, 36).distinct().limit(required.length).toArray();
        for (int i = 0; i < required.length; i++) {
            int perRound = 1 + random.nextInt(7);
            int rounds = 1 + random.nextInt(6);
            required[i] = perRound * rounds;
            int tool = i == size ? setting + 1 : setting;
            ItemStack unit = new ItemStack(Items.dye, perRound, i);
            ItemStack[] ingredients = tool < 0 ? new ItemStack[] { unit }
                    : new ItemStack[] { new ItemStack(Items.bone, 0, tool), unit };
            addPullRecipe(tree, i == size + 1 ? different : handler, new ItemStack(Items.dye, 1, i + 8),
                    rounds, ingredients);
            supplies.add(new ItemStack(Items.dye, 64, i));
            inventory[positions[i]] = new ItemStack(Items.dye, required[i] + 1 + random.nextInt(12), i);
        }
        addPullRecipe(tree, handler, new ItemStack(Items.diamond), 1, new ItemStack(Items.emerald));
        ItemStackAmount pull = CraftableMaterialPull.selectRecipe(new MaterialChain(tree, Collections.emptySet()),
                new ItemStackAmount(), ItemStackAmount.of(supplies), MachineFluids.EMPTY, handler, new ItemStack[36]);
        check(pull.size() == size, context + " excludes other settings and machines");
        for (int i = 0; i < size; i++) check(pull.getOrDefault(supplies.get(i), 0) == required[i],
                context + " pull amount " + i);
        Plan plan = new PlanSolver(tree, Collections.emptySet()).calculate(ItemStackAmount.of(Arrays.asList(inventory)),
                new ItemStackAmount(), tree.get(0).recipeId);
        check(plan.focusedBatch.size() == size, context + " tracked batch");
        int[] counts = new int[27];
        List<Integer> order = InputHints.order(inventory, plan.focusedBatch, counts);
        check(PreparationLayoutChecks.sortBackpack(inventory, order, counts), context + " server acceptance");
        InputHints.Backgrounds colors = new InputHints.Backgrounds();
        InputHints.order(inventory, plan.focusedBatch, counts, null, colors);
        boolean[] seen = new boolean[size];
        for (int i = 0; i < 27; i++) {
            ItemStack stack = inventory[9 + i];
            if (stack == null) continue;
            int kind = stack.getItemDamage();
            if (i < size) {
                check(kind < size && !seen[kind] && stack.stackSize == required[kind], context + " load " + i);
                seen[kind] = true;
                check(colors.colors(stack, 0).equals(Collections.singletonList(plan.focusedBatch.get(i).recipeColor)),
                        context + " recipe color " + i);
            } else check(colors.colors(stack, 0).isEmpty(), context + " spare " + i);
        }
    }

    private static void exercise(Random random, String handler, int planned, int[] units, int mode) {
        String context = handler + " x" + planned + " " + Arrays.toString(units) + " mode " + mode;
        int kinds = (int) Arrays.stream(units).filter(n -> n > 0).count();
        int[] original = new int[kinds];
        int[] installed = new int[kinds];
        ItemStack[] inputs = new ItemStack[units.length];
        List<ItemStack> slots = new ArrayList<>(), loaded = new ArrayList<>();
        int backpackRounds = planned, machineRounds = planned;
        for (int i = 0; i < units.length; i++) {
            if (units[i] < 0) {
                inputs[i] = new ItemStack(Items.bone, 0, -1 - units[i]);
                continue;
            }
            inputs[i] = new ItemStack(Items.dye, units[i], i);
            int quantity = mode == 0 ? units[i] : units[i] + random.nextInt(65 - units[i]);
            if (mode == 2 && i == 0) quantity = units[i] - 1;
            original[i] = quantity;
            if (quantity > 0) slots.add(new ItemStack(Items.dye, quantity, i));
            installed[i] = mode == 2 ? 1 : random.nextInt(units[i]);
            if (installed[i] > 0) loaded.add(new ItemStack(Items.dye, installed[i], i));
            // Independent arithmetic oracle. Never derive expectations from the production allocator.
            backpackRounds = Math.min(backpackRounds, quantity / units[i]);
            machineRounds = Math.min(machineRounds, (quantity + installed[i]) / units[i]);
        }
        slots.add(new ItemStack(Items.apple, 7));
        while (slots.size() < 27) slots.add(null);
        Collections.shuffle(slots, random);
        ItemStack[] inventory = new ItemStack[37];
        inventory[0] = new ItemStack(Items.stick);
        inventory[36] = new ItemStack(Items.paper);
        for (int i = 0; i < 27; i++) inventory[i + 9] = slots.get(i);
        List<BookmarkItem> tree = new ArrayList<>();
        addPullRecipe(tree, handler, new ItemStack(Items.diamond, 1 + random.nextInt(16)), planned, inputs);
        addPullRecipe(tree, handler, new ItemStack(Items.coal), 1, new ItemStack(Items.emerald));
        Plan plan = new PlanSolver(tree, Collections.emptySet()).calculate(
                ItemStackAmount.of(Arrays.asList(inventory)), new ItemStackAmount());
        Plan.Step step = plan.steps.stream().filter(s -> s.items.get(0).icon.getItem() == Items.diamond).findFirst().get();
        check(step.carriedCrafts == backpackRounds && plan.canPreview() == (backpackRounds > 0), context + " readiness");
        if (backpackRounds > 0) verify(inventory.clone(), step, units, original, new int[kinds], backpackRounds, null, context);

        MachineSnapshot.Port bus = new MachineSnapshot.Port(BUS, MachineSnapshot.ITEM, -1, false, loaded, Collections.emptyList());
        MachineSnapshot machine = new MachineSnapshot(true, false, Collections.emptyList(), Collections.singletonList(bus));
        verify(inventory, step, units, original, installed, machineRounds, machine, context);
    }

    private static Map<Integer, List<InputAllocation.Hint>> loads(ItemStack[] inventory, Plan.Step step, MachineSnapshot machine) {
        if (machine == null) return null;
        List<ItemStack> carried = new ArrayList<>();
        for (int i = 9; i < 36; i++) if (inventory[i] != null) carried.add(inventory[i]);
        InputAllocation allocation = new InputAllocation(carried, null);
        allocation.allocate(machine, BUS, Collections.singletonList(step));
        Map<Integer, List<InputAllocation.Hint>> loads = new HashMap<>();
        for (int i = 0; i < 27; i++) {
            List<InputAllocation.Hint> hints = allocation.hints.get(inventory[i + 9]);
            if (hints != null) loads.put(i, hints);
        }
        return loads;
    }

    private static void verify(ItemStack[] inventory, Plan.Step step, int[] units, int[] original, int[] installed,
            int rounds, MachineSnapshot machine, String context) {
        context += machine == null ? " inventory" : " bus";
        List<Plan.Step> batch = Collections.singletonList(step);
        int[] counts = new int[27];
        ItemStack hotbar = inventory[0], offhand = inventory[36];
        List<Integer> order = InputHints.order(inventory, batch, counts, loads(inventory, step, machine), null);
        check(PreparationLayoutChecks.sortBackpack(inventory, order, counts), context + " accepted");
        int[] totals = new int[original.length];
        int front = 0;
        for (int i = 0; i < original.length; i++) {
            int needed = Math.max(0, units[i] * rounds - installed[i]);
            if (needed == 0) continue;
            ItemStack stack = inventory[9 + front++];
            check(stack != null && stack.getItem() == Items.dye && stack.getItemDamage() == i
                    && stack.stackSize == needed, context + " exact load " + i + " expected " + needed + " got " + stack);
        }
        InputHints.Backgrounds colors = new InputHints.Backgrounds();
        Map<Integer, List<InputAllocation.Hint>> hints = loads(inventory, step, machine);
        order = InputHints.order(inventory, batch, counts, hints, colors);
        int apples = 0;
        for (int i = 0; i < 27; i++) {
            ItemStack stack = inventory[i + 9];
            if (stack == null) continue;
            if (stack.getItem() == Items.dye) totals[stack.getItemDamage()] += stack.stackSize;
            if (stack.getItem() == Items.apple) apples += stack.stackSize;
            boolean marked = hints == null ? !colors.colors(stack, 0).isEmpty() : hints.containsKey(i);
            check(marked == (i < front), context + " highlight " + i);
            check(order.get(i) == i && counts[i] == stack.stackSize, context + " repeat sort " + i);
        }
        check(Arrays.equals(totals, original) && apples == 7 && inventory[0] == hotbar && inventory[36] == offhand,
                context + " conservation");
    }
}
