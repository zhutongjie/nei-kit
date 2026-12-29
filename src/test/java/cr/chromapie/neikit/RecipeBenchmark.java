package cr.chromapie.neikit;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.world.ChunkPosition;

import codechicken.nei.ItemStackAmount;
import codechicken.nei.bookmark.BookmarkItem;

/** Opt in with NEIKIT_BENCHMARK=true. Report medians, never assert machine-specific timings. */
final class RecipeBenchmark {
    private static volatile Object consumed;

    static void run(Map<String, String> translations) {
        String handler = "gt.recipe.wiremill";
        translations.put(handler, "Wiremill");
        List<BookmarkItem> tree = new ArrayList<>();
        ItemStack[] backpack = new ItemStack[36];
        List<ItemStack> stock = new ArrayList<>();
        for (int i = 0; i < 48; i++) {
            MachineMarkerChecks.addPullRecipe(tree, handler, new ItemStack(Items.dye, 1, 80 + i),
                    16, new ItemStack(Items.dye, 1 + i % 4, i), new ItemStack(Items.bone, 0, 1));
            if (i < 18) backpack[9 + i] = new ItemStack(Items.dye, 32, i);
            if (i < 42) stock.add(new ItemStack(Items.dye, 64, i));
        }
        for (int i = 27; i < 36; i++) backpack[i] = new ItemStack(Items.apple, 7);
        ItemStackAmount carried = ItemStackAmount.of(Arrays.asList(backpack));
        ItemStackAmount staged = ItemStackAmount.of(stock);
        Map<Integer, BookmarkItem> bookmarks = new HashMap<>();
        for (int i = 0; i < tree.size(); i++) bookmarks.put(i * 2, tree.get(i));
        CraftingPlanTracker tracker = new CraftingPlanTracker();
        tracker.updateTree(bookmarks, Collections.emptySet());
        PlanSolver solver = new PlanSolver(tree, Collections.emptySet());
        Plan plan = solver.calculate(carried, staged);
        if (plan.focusedBatch.size() != 18) throw new AssertionError("Unexpected benchmark fixture");
        InputHints.Backgrounds colors = new InputHints.Backgrounds();
        ChunkPosition pos = new ChunkPosition(0, 0, 0);
        MachineSnapshot.Port bus = new MachineSnapshot.Port(pos, MachineSnapshot.ITEM, -1, false,
                Collections.emptyList(), Collections.emptyList());
        MachineSnapshot machine = new MachineSnapshot(true, false, Collections.emptyList(), Collections.singletonList(bus));
        List<ItemStack> stacks = Arrays.asList(Arrays.copyOfRange(backpack, 9, 36));
        measure("tree-stable", 400, () -> {
            tracker.updateTree(bookmarks, Collections.emptySet());
            return tracker;
        });
        measure("inventory-stable", 500, () -> {
            colors.refresh(backpack, plan);
            return colors;
        });
        measure("sort", 500, () -> InputHints.order(backpack, plan.focusedBatch, new int[27]));
        measure("machine", 40, () -> {
            InputAllocation allocation = new InputAllocation(stacks, null);
            allocation.allocate(machine, pos, plan.focusedBatch);
            return allocation.hints;
        });
        measure("planner", 12, () -> solver.calculate(carried, staged));
        measure("pull", 10, () -> CraftableMaterialPull.selectRecipe(
                new MaterialChain(tree, Collections.emptySet()), carried, staged, MachineFluids.EMPTY, handler, backpack));
    }

    private static void measure(String label, int count, Supplier<Object> action) {
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        com.sun.management.ThreadMXBean stats = bean instanceof com.sun.management.ThreadMXBean
                ? (com.sun.management.ThreadMXBean) bean : null;
        boolean memory = stats != null && stats.isThreadAllocatedMemorySupported() && stats.isThreadAllocatedMemoryEnabled();
        long id = Thread.currentThread().getId();
        long[] times = new long[7], bytes = new long[7];
        for (int pass = -4; pass < times.length; pass++) {
            long allocated = memory ? stats.getThreadAllocatedBytes(id) : 0;
            long start = System.nanoTime();
            for (int i = 0; i < count; i++) consumed = action.get();
            if (pass < 0) continue;
            times[pass] = (System.nanoTime() - start) / count;
            bytes[pass] = memory ? (stats.getThreadAllocatedBytes(id) - allocated) / count : -1;
        }
        Arrays.sort(times);
        Arrays.sort(bytes);
        System.out.printf(Locale.ROOT, "BENCH %s %.3f us/op %d bytes/op%n", label, times[3] / 1000.0, bytes[3]);
    }
}
