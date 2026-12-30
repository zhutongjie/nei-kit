package cr.chromapie.neikit;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.inventory.GuiInventory;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerFurnace;
import net.minecraft.inventory.ContainerWorkbench;
import net.minecraft.inventory.Slot;
import net.minecraft.inventory.SlotCrafting;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkPosition;
import net.minecraftforge.fluids.IFluidHandler;

import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import codechicken.lib.gui.GuiDraw;
import codechicken.nei.api.IGuiContainerOverlay;
import codechicken.nei.guihook.GuiContainerManager;
import codechicken.nei.guihook.IContainerDrawHandler;
import codechicken.nei.guihook.IContainerInputHandler;
import codechicken.nei.recipe.StackInfo;
import cpw.mods.fml.client.registry.ClientRegistry;
import cpw.mods.fml.common.Loader;
import cr.chromapie.neikit.InputAllocation.Hint;
import cr.chromapie.neikit.MachineReadiness.Allocation;
import cr.chromapie.neikit.MachineReadiness.Supply;
import cr.chromapie.neikit.MachineSnapshot.Port;
import cr.chromapie.neikit.preparation.Preparation;
import cr.chromapie.neikit.preparation.PreparationClient;

public final class InputHints implements IContainerDrawHandler, IContainerInputHandler {
    static final InputHints INSTANCE = new InputHints();
    private static final int EDGE = 17;
    private static final int PERIMETER = 4 * EDGE;
    private static final int[] FRAME_X = new int[PERIMETER];
    private static final int[] FRAME_Y = new int[PERIMETER];

    static {
        for (int i = 0; i < EDGE; i++) {
            FRAME_X[i] = i;
            FRAME_X[EDGE + i] = EDGE;
            FRAME_Y[EDGE + i] = i;
            FRAME_X[2 * EDGE + i] = EDGE - i;
            FRAME_Y[2 * EDGE + i] = EDGE;
            FRAME_Y[3 * EDGE + i] = EDGE - i;
        }
    }
    private GuiContainer screen;
    private KeyBinding sortKey;
    private KeyBinding openKey;
    private KeyBinding depositKey;

    void registerPreparationKeys() {
        openKey = new KeyBinding("neikit.preparation.open", Keyboard.KEY_NONE, "key.categories.neikit");
        ClientRegistry.registerKeyBinding(openKey);
        depositKey = new KeyBinding("neikit.preparation.deposit", Keyboard.KEY_NONE, "key.categories.neikit");
        ClientRegistry.registerKeyBinding(depositKey);
        sortKey = new KeyBinding("neikit.preparation.sort", Keyboard.KEY_NONE, "key.categories.neikit");
        ClientRegistry.registerKeyBinding(sortKey);
        // Handle a bound recipe key before NEI's own recipe lookup. Unhandled keys pass through.
        GuiContainerManager.inputHandlers.addFirst(this);
    }

    boolean sortBound() {
        return sortKey != null && sortKey.getKeyCode() != Keyboard.KEY_NONE;
    }

    private static boolean pressed(KeyBinding key) {
        if (key == null || !key.isPressed()) return false;
        // Drain repeats in a GUI too, so closing it cannot trigger a second transfer.
        while (key.isPressed()) {}
        return key.getKeyCode() != Keyboard.KEY_NONE;
    }

    void pollPreparationKeys(Minecraft mc) {
        boolean open = pressed(openKey);
        boolean deposit = pressed(depositKey);
        if (mc.currentScreen != null) return;
        if (open) PreparationClient.open();
        else if (deposit) PreparationClient.deposit(Settings.depositRecipeOnly);
    }

    private boolean containerKey(GuiContainer gui, int code) {
        if (gui.mc.currentScreen != gui || codechicken.nei.LayoutManager.getInputFocused() != null) return false;
        if (code == openKey.getKeyCode()) return PreparationClient.open();
        if (code == depositKey.getKeyCode() && (gui instanceof GuiInventory || PreparationClient.isPreparationScreen(gui))) {
            return PreparationClient.deposit(Settings.depositRecipeOnly);
        }
        return code == sortKey.getKeyCode() && sort(gui);
    }

    @Override
    public boolean keyTyped(GuiContainer gui, char key, int code) {
        if (code <= 0 || Keyboard.isRepeatEvent()) return false;
        return containerKey(gui, code);
    }

    @Override
    public boolean mouseClicked(GuiContainer gui, int x, int y, int button) {
        if (button < 0 || button >= 100) return false;
        int code = button - 100;
        return containerKey(gui, code);
    }

    private boolean sort(GuiContainer gui) {
        if (gui == null || gui.mc.currentScreen != gui || !PreparationClient.available()
                || codechicken.nei.LayoutManager.getInputFocused() != null
                || gui.mc.thePlayer == null || gui.mc.thePlayer.openContainer != gui.inventorySlots
                || gui.mc.thePlayer.inventory.getItemStack() != null) return false;
        List<Plan.Step> steps = new ArrayList<>();
        Map<Integer, List<Hint>> loads = null;
        Plan inventory = inventoryPlan(gui);
        if (inventory != null) {
            steps.addAll(inventory.focusedBatch);
        } else if (PreparationClient.isPreparationScreen(gui) && trackedPlan.focusedStep() != null) {
            steps.addAll(trackedPlan.focusedBatch);
        } else if (window != null && gui == screen && window.container == gui.inventorySlots) {
            loads = window.loads();
            if (loads.isEmpty()) return false;
            steps.addAll(window.selected);
        }
        if (steps.isEmpty()) return false;
        int[] counts = new int[27];
        PreparationClient.sortInventory(gui, order(gui.mc.thePlayer.inventory.mainInventory, steps, counts, loads, null), counts);
        return true;
    }

    static List<Integer> order(ItemStack[] inventory, List<Plan.Step> steps, int[] counts) {
        return order(inventory, steps, counts, null, null);
    }

    static List<Integer> order(ItemStack[] inventory, List<Plan.Step> steps, int[] counts,
            Map<Integer, List<Hint>> loads, Backgrounds colors) {
        java.util.Arrays.fill(counts, 0);
        List<Integer> indices = new ArrayList<>();
        List<Integer> empty = new ArrayList<>();
        int[] left = new int[27];
        for (int i = 0; i < left.length; i++) {
            ItemStack stack = inventory[i + 9];
            if (stack == null) empty.add(i);
            else left[i] = stack.stackSize;
        }
        int[] hotbar = new int[9];
        if (colors != null) {
            for (int i = 0; i < hotbar.length; i++) hotbar[i] = inventory[i] == null ? 0 : inventory[i].stackSize;
        }
        int free = empty.size();
        for (Plan.Step step : steps) {
            if (loads != null) {
                // The live allocator has already credited machine ports, tools and alternative inputs.
                List<Integer> sources = new ArrayList<>();
                for (Map.Entry<Integer, List<Hint>> entry : loads.entrySet()) {
                    if (left[entry.getKey()] == 0) continue;
                    for (Hint hint : entry.getValue()) {
                        if (hint.step == step) {
                            sources.add(entry.getKey());
                            break;
                        }
                    }
                }
                sources.sort(java.util.Comparator.comparingInt(i -> rank(step, inventory[i + 9])));
                for (int i : sources) {
                    for (Hint hint : loads.get(i)) {
                        if (hint.step != step || left[i] == 0) continue;
                        int take = (int) Math.min(left[i], hint.amount);
                        if (take < left[i] && (!Settings.splitStacks || free == 0)) take = left[i];
                        if (take < left[i]) free--;
                        counts[indices.size()] = take;
                        indices.add(i);
                        left[i] -= take;
                    }
                }
                continue;
            }
            long[][] assignments = alternatives(step, inventory, left, hotbar);
            for (int input = 0; input < step.sortInputs.size(); input++) {
                List<ItemStack> variants = step.sortInputs.get(input);
                long needed = required(step, variants);
                for (int i = 0; i < left.length && needed > 0; i++) {
                    if (left[i] == 0) continue;
                    ItemStack stack = inventory[i + 9];
                    int take = assignments == null
                            ? (matches(variants, stack) ? (int) Math.min(needed, left[i]) : 0)
                            : (int) Math.min(left[i], assignments[input][i]);
                    if (take == 0) continue;
                    if (colors != null) colors.colors(stack, step.recipeColor);
                    if (take < left[i] && (!Settings.splitStacks || free == 0)) take = left[i];
                    if (take < left[i]) free--;
                    counts[indices.size()] = take;
                    indices.add(i);
                    left[i] -= take;
                    needed -= take;
                }
                // Only highlight the hotbar for quantities the main inventory could not supply.
                if (colors != null) for (int i = 0; i < hotbar.length && needed > 0; i++) {
                    ItemStack stack = inventory[i];
                    if (hotbar[i] == 0) continue;
                    int take = assignments == null
                            ? (matches(variants, stack) ? (int) Math.min(needed, hotbar[i]) : 0)
                            : (int) Math.min(hotbar[i], assignments[input][left.length + i]);
                    if (take == 0) continue;
                    colors.colors(stack, step.recipeColor);
                    hotbar[i] -= take;
                    needed -= take;
                }
            }
        }
        // Finish all recipe groups before their remainders. Stable order makes a second sort idempotent.
        for (int i = 0, assigned = indices.size(); i < assigned; i++) {
            int source = indices.get(i);
            if (left[source] == 0) continue;
            counts[indices.size()] = left[source];
            indices.add(source);
            left[source] = 0;
        }
        for (int i = 0; i < left.length; i++) {
            if (left[i] == 0) continue;
            counts[indices.size()] = left[i];
            indices.add(i);
        }
        indices.addAll(empty.subList(0, free));
        return indices;
    }

    private static long required(Plan.Step step, List<ItemStack> variants) {
        if (variants.isEmpty()) return 0;
        int unit = variants.get(0).stackSize;
        long rounds = Math.max(1, step.carriedCrafts);
        return unit <= 0 ? 0 : Math.min(rounds, Integer.MAX_VALUE / unit) * unit;
    }

    // An earlier flexible input must not consume the only stack a later input accepts.
    // Use the machine allocator only for recipes with substitutions. Preserve existing
    // slot order whenever the greedy assignment fits, including on repeated sorts.
    private static long[][] alternatives(Plan.Step step, ItemStack[] inventory, int[] left, int[] hotbar) {
        if (step.sortInputs.size() < 2) return null;
        boolean flexible = false;
        for (List<ItemStack> variants : step.sortInputs) {
            if (variants.size() > 1) {
                flexible = true;
                break;
            }
        }
        if (!flexible) return null;
        List<Supply> supplies = new ArrayList<>(left.length + hotbar.length);
        for (int i = 0; i < left.length; i++) supplies.add(new Supply(inventory[i + 9], null, left[i], false));
        for (int i = 0; i < hotbar.length; i++) supplies.add(new Supply(inventory[i], null, hotbar[i], false));
        Allocation allocation = new Allocation(step.sortInputs.size(), supplies);
        for (int i = 0; i < step.sortInputs.size(); i++) {
            List<ItemStack> variants = step.sortInputs.get(i);
            long need = required(step, variants);
            for (int j = 0; j < supplies.size(); j++) {
                Supply supply = supplies.get(j);
                if (supply.item == null || !matches(variants, supply.item)) continue;
                allocation.matches[i][j] = true;
                if (j >= left.length) continue;
                long take = Math.min(need, supply.remaining);
                allocation.assigned[i][j] = take;
                supply.remaining -= take;
                need -= take;
            }
            if (need > 0) need -= allocation.satisfy(i, need, left.length);
            if (need > 0) allocation.satisfy(i, need);
        }
        return allocation.assigned;
    }

    private static boolean matches(List<ItemStack> variants, ItemStack stack) {
        for (int i = 0; i < variants.size(); i++) {
            if (StackInfo.equalItemAndNBT(variants.get(i), stack, true)) return true;
        }
        return false;
    }

    private static int rank(Plan.Step step, ItemStack stack) {
        for (int i = 0; i < step.sortInputs.size(); i++) {
            if (matches(step.sortInputs.get(i), stack)) return i;
        }
        return Integer.MAX_VALUE;
    }

    private Window window;
    private final Backgrounds backgrounds = new Backgrounds();
    private GuiContainer inventoryScreen;
    private Plan inventoryPlan;
    private Plan trackedPlan = Plan.NO_TREE;

    static final class Backgrounds {
        private final ItemStack[] sources = new ItemStack[36];
        private final ItemStack[] snapshots = new ItemStack[36];
        private Plan current;
        private boolean split;
        private Map<ItemStack, List<Hint>> machine;

        void refresh(Map<ItemStack, List<Hint>> hints) {
            if (machine == hints) return;
            clear();
            machine = hints;
            hints.forEach((stack, loads) -> {
                for (Hint hint : loads) colors(stack, hint.color);
            });
        }

        void refresh(ItemStack[] inventory, Plan plan) {
            boolean changed = current != plan || split != Settings.splitStacks;
            for (int i = 0; i < sources.length; i++) {
                ItemStack stack = inventory[i];
                // Server sync can replace an equal stack, or change the same object's count or NBT.
                if (sources[i] != stack || !ItemStack.areItemStacksEqual(snapshots[i], stack)) {
                    changed = true;
                    sources[i] = stack;
                    snapshots[i] = ItemStack.copyItemStack(stack);
                }
            }
            if (!changed) return;
            machine = null;
            byStack.clear();
            order(inventory, plan.focusedBatch, new int[27], null, this);
            current = plan;
            split = Settings.splitStacks;
        }

        // Two equal stacks can have different destinations, even when their sizes also match.
        private final Map<ItemStack, List<Integer>> byStack = new IdentityHashMap<>();

        List<Integer> colors(ItemStack stack, int color) {
            if (color == 0) return byStack.getOrDefault(stack, Collections.emptyList());
            List<Integer> colors = byStack.computeIfAbsent(stack, key -> new ArrayList<>());
            if (!colors.contains(color)) colors.add(color);
            return colors;
        }

        void clear() {
            machine = null;
            if (!byStack.isEmpty()) byStack.clear();
            if (current == null) return;
            current = null;
            java.util.Arrays.fill(sources, null);
            java.util.Arrays.fill(snapshots, null);
        }
    }

    void closeScreen() {
        MachineRecipePanel.reset();
        backgrounds.clear();
        window = null;
        screen = null;
        inventoryScreen = null;
        inventoryPlan = null;
        trackedPlan = Plan.NO_TREE;
    }

    static Plan inventoryPlan(GuiContainer gui) {
        return gui != null && gui == INSTANCE.inventoryScreen && gui == Minecraft.getMinecraft().currentScreen
                ? INSTANCE.inventoryPlan : null;
    }

    static List<Plan.Step> machineBatch(GuiContainer gui) {
        Window current = INSTANCE.window;
        return gui == INSTANCE.screen && current != null && current.container == gui.inventorySlots
                && gui == Minecraft.getMinecraft().currentScreen ? current.selected : Collections.emptyList();
    }

    static long machineRounds(Plan.Step step) {
        Window current = INSTANCE.window;
        return current == null || current.allocation == null ? 0 : current.allocation.rounds(step);
    }

    static boolean matchesPreview(Plan plan, Iterable<List<Plan.Step>> matches) {
        if (plan == null || plan.focusedStep() == null) return false;
        // PlanSolver places the selected recipe first, even for shared inputs.
        for (List<Plan.Step> steps : matches) {
            if (steps.contains(plan.focusedStep())) return true;
        }
        return false;
    }

    // A bus can serve multiple controllers. Once the tracked recipe matches, only the
    // displayed batch may reserve carried material, including on a shared bus.
    static void scopeWindow(Plan plan, Map<ChunkPosition, List<Plan.Step>> matching) {
        if (!matchesPreview(plan, matching.values())) return;
        matching.replaceAll((pos, steps) -> plan.focusedBatch.stream()
                .filter(steps::contains).collect(Collectors.toList()));
        matching.values().removeIf(List::isEmpty);
    }

    private InputHints() {}

    void update(Minecraft mc, Plan plan, RecipeMachines catalog, MachineProbeClient probe) {
        GuiContainer gui = (Settings.inputHints || Settings.inventoryHints || Settings.inventoryPreview
                || Settings.machinePreview || Preparation.enabled) && plan.state == Plan.State.ACTIVE && mc.thePlayer != null
                && mc.currentScreen instanceof GuiContainer && !(mc.currentScreen instanceof IGuiContainerOverlay)
                ? (GuiContainer) mc.currentScreen : null;
        trackedPlan = gui == null ? Plan.NO_TREE : plan;
        inventoryScreen = gui instanceof GuiInventory
                && plan.focusedStep() != null ? gui : null;
        inventoryPlan = inventoryScreen == null ? null : plan;
        if (gui != null && (gui.inventorySlots != mc.thePlayer.openContainer
                || gui.inventorySlots == mc.thePlayer.inventoryContainer)) gui = null;
        if (screen != gui || gui != null && window != null && window.container != gui.inventorySlots) {
            screen = gui;
            window = null;
            if (gui != null) {
                TileEntity tile = MachineWindow.tile(gui.inventorySlots);
                if (tile != null || gui.inventorySlots instanceof ContainerWorkbench) {
                    window = new Window(gui.inventorySlots, tile);
                }
            }
        }
        if (window != null && window.tile != null && window.tile.isInvalid()) window = null;
        boolean changed = probe.watch(mc, window != null && window.watch ? window.container : null);
        if (window != null) window.update(mc.thePlayer, plan, catalog, probe.inputs, changed);
        if (inventoryScreen != null && Settings.inventoryHints) {
            backgrounds.refresh(mc.thePlayer.inventory.mainInventory, plan);
        } else if (window != null && Settings.inputHints) {
            backgrounds.refresh(window.highlighted);
        } else {
            backgrounds.clear();
        }
    }

    private static final class Window {
        final Container container;
        final TileEntity tile;
        final ChunkPosition opened;
        final boolean watch;
        private Map<ItemStack, List<Hint>> highlighted = Collections.emptyMap();
        private final Map<ChunkPosition, List<Plan.Step>> matching = new LinkedHashMap<>();
        private final BitSet seenPlayer = new BitSet();
        private final BitSet seenMachine = new BitSet();
        private Slot[] slots = new Slot[0];
        private ItemStack[] stacks = new ItemStack[0];
        private boolean[] playerSlot = new boolean[0];
        private ItemStack cursor;
        private Plan plan;
        private List<Plan.Step> selected = Collections.emptyList();
        private InputAllocation allocation;
        private int revision;

        Window(Container container, TileEntity tile) {
            this.container = container;
            this.tile = tile;
            opened = tile == null ? new ChunkPosition(0, 0, 0) : new ChunkPosition(tile.xCoord, tile.yCoord, tile.zCoord);
            watch = MachineWindow.isGregTech(tile) || tile instanceof IFluidHandler;
        }

        void update(EntityPlayer player, Plan current, RecipeMachines catalog, Map<ChunkPosition, MachineSnapshot> inputs,
                boolean changed) {
            int version = catalog.refresh();
            if (current != plan || version != revision || changed) {
                changed = true;
                plan = current;
                revision = version;
                matching.clear();
                if (inputs.isEmpty() && !MachineWindow.multiblock(tile)) {
                    match(player, catalog, opened);
                } else {
                    for (ChunkPosition pos : inputs.keySet()) match(player, catalog, pos);
                }
                scopeWindow(plan, matching);
            }
            if (!matching.isEmpty() && !readSlots(player) && !changed) return;
            highlighted = Collections.emptyMap();
            selected = Collections.emptyList();
            allocation = null;
            if (matching.isEmpty()) return;
            // Some containers expose the hotbar or the bottom row first. Reserve sorted slots first.
            Map<Integer, ItemStack> carried = new java.util.TreeMap<>();
            List<ItemStack> loaded = new ArrayList<>();
            for (int i = 0; i < slots.length; i++) {
                if (stacks[i] == null) continue;
                if (playerSlot[i]) {
                    int index = slots[i].getSlotIndex();
                    carried.put(index < Backpack.HOTBAR ? index + Backpack.SIZE : index, stacks[i]);
                } else loaded.add(stacks[i]);
            }
            List<ItemStack> inventory = new ArrayList<>(carried.values());
            allocation = new InputAllocation(inventory, cursor);
            matching.forEach((pos, steps) -> {
                MachineSnapshot snapshot = inputs.get(pos);
                if (snapshot == null) {
                    Port local = new Port(opened, MachineSnapshot.ITEM, -1, false, loaded, Collections.emptyList());
                    snapshot = new MachineSnapshot(true, false, Collections.emptyList(), Collections.singletonList(local));
                } else {
                    snapshot = snapshot.withOpenItems(opened, loaded);
                }
                allocation.allocate(snapshot, pos.equals(opened) ? null : opened, steps, true);
            });
            highlighted = allocation.hints;
            selected = allocation.steps();
        }

        private void match(EntityPlayer player, RecipeMachines catalog, ChunkPosition pos) {
            Block block;
            ItemStack catalyst;
            if (container instanceof ContainerFurnace || container instanceof ContainerWorkbench) {
                block = container instanceof ContainerFurnace ? Blocks.furnace : Blocks.crafting_table;
                catalyst = new ItemStack(block);
            } else {
                block = player.worldObj.getBlock(pos.chunkPosX, pos.chunkPosY, pos.chunkPosZ);
                catalyst = RecipeMachines.pick(block, player.worldObj, player, pos);
            }
            java.util.Set<String> maps = MachineWindow.recipeMaps(player.worldObj.getTileEntity(
                    pos.chunkPosX, pos.chunkPosY, pos.chunkPosZ));
            Map<String, Boolean> supported = new HashMap<>();
            List<Plan.Step> steps = Stream.concat(plan.displaySteps.stream(), plan.blocked.stream())
                    .filter(step -> supported.computeIfAbsent(step.handlerId,
                            handler -> catalog.matchesWindow(handler, maps, block, catalyst)))
                    .collect(Collectors.toList());
            if (!steps.isEmpty()) matching.put(pos, steps);
        }

        private boolean readSlots(EntityPlayer player) {
            boolean changed = slots.length != container.inventorySlots.size();
            if (changed) {
                slots = new Slot[container.inventorySlots.size()];
                stacks = new ItemStack[slots.length];
                playerSlot = new boolean[slots.length];
            }
            seenPlayer.clear();
            seenMachine.clear();
            for (int i = 0; i < slots.length; i++) {
                Slot slot = (Slot) container.inventorySlots.get(i);
                int index = slot.getSlotIndex();
                boolean playerInventory = index >= 0 && slot.isSlotInInventory(player.inventory, index);
                boolean carried = playerInventory && index < Backpack.size(player.inventory.mainInventory);
                BitSet seen = carried ? seenPlayer : seenMachine;
                ItemStack stack = index < 0 || playerInventory && !carried || seen.get(index) ? null : slot.getStack();
                if (stack != null) {
                    boolean real = stack.stackSize > 0 && MachineWindow.interactive(slot, player)
                            && (carried ? ItemStack.areItemStacksEqual(stack, player.inventory.mainInventory[index])
                                    : MachineWindow.input(container, tile, slot, stack) && !StackInfo.isFluidDisplayItem(stack));
                    if (real) seen.set(index);
                    else stack = null;
                }
                if (slots[i] != slot || playerSlot[i] != carried || !ItemStack.areItemStacksEqual(stacks[i], stack)) {
                    slots[i] = slot;
                    playerSlot[i] = carried;
                    stacks[i] = ItemStack.copyItemStack(stack);
                    changed = true;
                }
            }
            ItemStack held = player.inventory.getItemStack();
            if (!ItemStack.areItemStacksEqual(cursor, held)) {
                cursor = ItemStack.copyItemStack(held);
                changed = true;
            }
            return changed;
        }

        Map<Integer, List<Hint>> loads() {
            Map<Integer, List<Hint>> result = new LinkedHashMap<>();
            for (Slot slot : slots) {
                if (slot == null) continue;
                int index = slot.getSlotIndex();
                if (index < 9 || index >= 36) continue;
                List<Hint> hints = currentHints(slot);
                if (hints != null) result.put(index - 9, hints);
            }
            return result;
        }

        ItemStack currentStack(Slot slot) {
            if (slot == null || highlighted.isEmpty()) return null;
            int i = slot.slotNumber;
            if (i < 0 || i >= slots.length || slots[i] != slot || !playerSlot[i]) return null;
            ItemStack snapshot = stacks[i];
            return snapshot != null && highlighted.containsKey(snapshot)
                    && ItemStack.areItemStacksEqual(snapshot, slot.getStack()) ? snapshot : null;
        }

        List<Hint> currentHints(Slot slot) {
            ItemStack stack = currentStack(slot);
            return stack == null ? null : highlighted.get(stack);
        }
    }

    public static List<Hint> hovered() {
        Window window = INSTANCE.window;
        GuiContainer screen = INSTANCE.screen;
        if (window == null || window.highlighted.isEmpty() || !Settings.inputHints
                || screen != Minecraft.getMinecraft().currentScreen || screen.mc.thePlayer.inventory.getItemStack() != null) return null;
        Slot slot = Preparation.enabled && PreparationClient.isModularScreen(screen)
                ? PreparationClient.hoveredSlot(screen) : GuiContainerManager.getSlotMouseOver(screen);
        return window.currentHints(slot);
    }

    public static void drawHeading(FontRenderer font, Rectangle area, List<Hint> hints) {
        if (Preparation.enabled) {
            PreparationClient.drawInputs(area, hints);
            return;
        }
        List<String> lines = new ArrayList<>();
        int width = 0;
        for (Hint hint : hints) {
            String line = I18n.format("neikit.machine.load", hint.amount) + "  "
                    + I18n.format("neikit.preparation.used_for") + " " + hint.name;
            lines.add(line);
            width = Math.max(width, font.getStringWidth(line));
        }
        int height = lines.size() * 10 - 2;
        area.x = Math.max(8, Math.min(area.x, GuiDraw.displaySize().width - width - 8));
        area.y = Math.max(area.y, height + 17);
        GuiDraw.drawMultilineTip(font, area.x, area.y - height - 9, lines);
    }

    private List<Integer> slotColors(GuiContainer gui, Slot slot) {
        if (gui != gui.mc.currentScreen || slot instanceof SlotCrafting) return Collections.emptyList();
        ItemStack stack;
        if (gui == inventoryScreen && Settings.inventoryHints) stack = slot.getStack();
        else if (gui == screen && Settings.inputHints && window != null) stack = window.currentStack(slot);
        else return Collections.emptyList();
        return stack == null ? Collections.emptyList() : backgrounds.colors(stack, 0);
    }

    @Override
    public void renderSlotOverlay(GuiContainer gui, Slot slot) {
        if (!Settings.animatedFrame) return;
        List<Integer> colors = slotColors(gui, slot);
        if (!colors.isEmpty()) drawFrame(slot.xDisplayPosition - 1, slot.yDisplayPosition - 1, colors);
    }

    private static void drawFrame(int x, int y, List<Integer> colors) {
        double phase = Minecraft.getSystemTime() % 2200L / 2200.0;
        double head = PERIMETER * (phase - 0.065 * Math.sin(phase * 2 * Math.PI));
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_COLOR_BUFFER_BIT);
        try {
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            Tessellator tess = Tessellator.instance;
            tess.startDrawingQuads();
            for (int i = 0; i < PERIMETER; i++) {
                int color = colors.get(i * colors.size() / PERIMETER);
                double behind = (head - i + PERIMETER) % PERIMETER;
                double glow = Math.max(0, 1 - Math.min(behind / 15, (PERIMETER - behind) / 1.6));
                glow *= glow;
                tess.setColorRGBA(tint(color >> 16, glow), tint(color >> 8, glow), tint(color, glow), (int) (195 + 60 * glow));
                int px = x + FRAME_X[i];
                int py = y + FRAME_Y[i];
                tess.addVertex(px, py + 1, 0);
                tess.addVertex(px + 1, py + 1, 0);
                tess.addVertex(px + 1, py, 0);
                tess.addVertex(px, py, 0);
            }
            tess.draw();
        } finally {
            GL11.glPopAttrib();
        }
    }

    private static int tint(int channel, double glow) {
        return (int) ((channel & 255) * (1 - glow) + 255 * glow);
    }

    @Override public void onPreDraw(GuiContainer gui) {}
    @Override public void renderObjects(GuiContainer gui, int x, int y) {}
    @Override public void postRenderObjects(GuiContainer gui, int x, int y) {
        if (!Preparation.enabled || gui != Minecraft.getMinecraft().currentScreen) return;
        PreparationClient.drawNotice(gui);
    }

    // A programmer has no tile; a bus can have a matching recipe before it has a complete load.
    static Plan.Step setupStep(Plan plan, List<Plan.Step> ready, java.util.Collection<List<Plan.Step>> matches) {
        if (!ready.isEmpty()) return ready.get(0);
        if (!matches.isEmpty()) {
            for (List<Plan.Step> steps : matches) {
                if (!steps.isEmpty()) return steps.get(0);
            }
            return null;
        }
        if (plan.focusedStep() != null) return plan.focusedStep();
        for (Plan.Step step : plan.displaySteps) {
            if (step.recipeId != null) return step;
        }
        return null;
    }

    static int setupLabelY(Rectangle main, Rectangle panel, int height, int screenHeight) {
        // Leave room for the machine's title tab even when the selector opens inside it.
        int above = Math.min(main.y, panel.y) - height - 19;
        if (above >= 2) return above;
        int below = Math.max(main.y + main.height, panel.y + panel.height) + 3;
        return below + height <= screenHeight - 2 ? below : -1;
    }

    void drawSetup(GuiContainer gui) {
        if ((!Settings.circuitHints && !Settings.showReusableItems) || trackedPlan.state != Plan.State.ACTIVE
                || !Loader.isModLoaded("gregtech")) return;
        boolean modern = PreparationClient.isModularScreen(gui);
        if (!modern && (!Settings.showReusableItems || !Loader.isModLoaded("modularui")
                || !CoverHints.Legacy.supports(gui))) return;
        Window current = gui == screen && window != null && window.container == gui.inventorySlots ? window : null;
        boolean matched = current != null && !current.matching.isEmpty();
        Plan.Step step = setupStep(trackedPlan, machineBatch(gui),
                matched ? current.matching.values() : Collections.emptyList());
        if (step == null) return;
        if (!modern) {
            if (!step.reusable.isEmpty()) CoverHints.Legacy.visit(gui, step, SetupHints::markReusable);
            return;
        }
        boolean bus = current != null && MachineWindow.inputBus(current.tile);
        SetupHints.draw(gui, step, matched, bus);
    }

    @Override public void onKeyTyped(GuiContainer gui, char key, int code) {}
    @Override public boolean lastKeyTyped(GuiContainer gui, char key, int code) { return false; }
    @Override public void onMouseClicked(GuiContainer gui, int x, int y, int button) {}
    @Override public void onMouseUp(GuiContainer gui, int x, int y, int button) {}
    @Override public boolean mouseScrolled(GuiContainer gui, int x, int y, int delta) { return false; }
    @Override public void onMouseScrolled(GuiContainer gui, int x, int y, int delta) {}
    @Override public void onMouseDragged(GuiContainer gui, int x, int y, int button, long time) {}
    @Override
    public void renderSlotUnderlay(GuiContainer gui, Slot slot) {
        List<Integer> colors = slotColors(gui, slot);
        for (int i = 0; i < colors.size(); i++) {
            int start = 16 * i / colors.size();
            int end = 16 * (i + 1) / colors.size();
            GuiDraw.drawRect(slot.xDisplayPosition + start, slot.yDisplayPosition, end - start, 16,
                    (Math.round(Settings.tintPercent * 2.55F) << 24) | (colors.get(i) & 0xFFFFFF));
        }
    }
}
