package cr.chromapie.neikit;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.item.ItemStack;
import net.minecraft.world.ChunkPosition;
import net.minecraftforge.fluids.FluidStack;

import codechicken.nei.NEIClientUtils;
import codechicken.nei.recipe.StackInfo;
import cr.chromapie.neikit.MachineReadiness.Allocation;
import cr.chromapie.neikit.MachineReadiness.Demand;
import cr.chromapie.neikit.MachineReadiness.OrderedInput;
import cr.chromapie.neikit.MachineReadiness.Supply;
import cr.chromapie.neikit.MachineSnapshot.Port;

/** Reserves physical stacks only after an entire step fits one compatible input group. */
public final class InputAllocation {
    final Map<ItemStack, List<Hint>> hints = new IdentityHashMap<>();
    private final Map<Object, Long> used = new IdentityHashMap<>();
    private final Map<Plan.Step, Long> assigned = new LinkedHashMap<>();
    private Plan.Step first;
    private final List<ItemStack> carried;
    private final ItemStack cursor;
    private final List<ItemStack> virtualMolds;

    InputAllocation(List<ItemStack> inventory, ItemStack cursor) {
        this(inventory, cursor, Collections.emptyList());
    }

    InputAllocation(List<ItemStack> inventory, ItemStack cursor, List<ItemStack> virtualMolds) {
        this.cursor = cursor;
        this.virtualMolds = virtualMolds;
        carried = new ArrayList<>(inventory.size() + 1);
        if (cursor != null) carried.add(cursor);
        carried.addAll(inventory);
    }

    void allocate(MachineSnapshot machine, ChunkPosition openPort, List<Plan.Step> steps) {
        allocate(machine, openPort, steps, false);
    }

    void allocate(MachineSnapshot machine, ChunkPosition openPort, List<Plan.Step> steps, boolean oneBatch) {
        if (!machine.formed) return;
        List<List<Port>> groups = machine.ordered ? Collections.singletonList(machine.ports) : MachineReadiness.groups(machine);
        for (Plan.Step step : steps) {
            if (step.machineDemands.isEmpty() || assigned(step)) continue;
            if (oneBatch && first != null && (!Settings.batchMachines || !first.compatible(step))) continue;
            Trial best = null;
            Demand single = machine.ordered ? null : singleMaterial(step);
            for (List<Port> group : groups) {
                if (openPort != null && !contains(group, openPort)) continue;
                long limit = single == null ? step.crafts : availableRounds(step, single, group);
                if (limit == 0 || best != null && best.rounds > limit) continue;
                Trial trial = WholeRounds.best(limit, rounds -> {
                    Trial attempt = new Trial(group, openPort, rounds);
                    return attempt.prepare(step, machine.ordered) ? attempt : null;
                });
                if (trial != null && (best == null || trial.rounds > best.rounds
                        || trial.rounds == best.rounds && trial.transfer < best.transfer)) {
                    best = trial;
                    if (trial.rounds == step.crafts && trial.transfer == 0) break;
                }
            }
            if (best == null) continue;
            best.reserved.forEach((stack, amount) -> used.merge(stack, amount, Long::sum));
            // A shared hatch may report more than one controller for the same step.
            int color = step.recipeColor != 0 ? step.recipeColor : Color.HSBtoRGB((float) ((0.46 + assigned.size() * 0.61803398875) % 1), 0.78F, 1F);
            if (first == null) first = step;
            assigned.put(step, best.rounds);
            best.toLoad.forEach((stack, amount) -> hints.computeIfAbsent(stack, key -> new ArrayList<>())
                    .add(new Hint(step, color, amount)));
        }
    }

    private static boolean contains(List<Port> group, ChunkPosition pos) {
        for (Port port : group) {
            if (port.pos.equals(pos)) return true;
        }
        return false;
    }

    // One consumed material plus any number of reusable tools needs no binary search.
    // Ordered, mixed, and probabilistic recipes still use full allocation trials.
    private static Demand singleMaterial(Plan.Step step) {
        if (step.crafts <= 0) return null;
        Demand result = null;
        for (Demand demand : step.machineDemands) {
            if (demand.requested <= 0) continue;
            if (result != null || !demand.fluids.isEmpty() || demand.originalFluid != null
                    || demand.requested % step.crafts != 0) return null;
            result = demand;
        }
        return result;
    }

    private long availableRounds(Plan.Step step, Demand demand, List<Port> group) {
        long available = 0;
        for (Port port : group) {
            if (!physical(port)) continue;
            for (ItemStack stack : port.items) {
                if (demand.matches(stack)) available += stack.stackSize - used.getOrDefault(stack, 0L);
            }
        }
        for (ItemStack stack : carried) {
            if (available >= demand.requested) return step.crafts;
            if (demand.matches(stack) && !StackInfo.isFluidDisplayItem(stack)) {
                available += stack.stackSize - used.getOrDefault(stack, 0L);
            }
        }
        return Math.min(step.crafts, available / (demand.requested / step.crafts));
    }

    boolean assigned(Plan.Step step) {
        return assigned.containsKey(step);
    }

    long rounds(Plan.Step step) {
        return assigned.getOrDefault(step, 0L);
    }

    List<Plan.Step> steps() {
        return new ArrayList<>(assigned.keySet());
    }

    public static final class Hint {
        final Plan.Step step;
        public final ItemStack product;
        public final String name;
        public final int color;
        public final long amount;

        Hint(Plan.Step step, int color, long amount) {
            this.step = step;
            product = step.items.get(0).icon;
            name = step.items.get(0).name;
            this.color = color;
            this.amount = amount;
        }
    }

    private final class Trial {
        final List<Port> ports;
        final ChunkPosition openPort;
        final Map<Object, Long> reserved = new IdentityHashMap<>();
        final Map<ItemStack, Long> toLoad = new IdentityHashMap<>();
        final Map<Demand, Port> targets = new IdentityHashMap<>();
        long transfer;

        final long rounds;

        Trial(List<Port> ports, ChunkPosition openPort, long rounds) {
            this.rounds = rounds;
            this.ports = ports;
            this.openPort = openPort;
        }

        boolean prepare(Plan.Step step, boolean ordered) {
            List<Demand> items = new ArrayList<>();
            List<Demand> fluids = new ArrayList<>();
            List<Demand> tools = new ArrayList<>();
            if (ordered) {
                if (step.orderedInputs.isEmpty()) return false;
                for (OrderedInput input : step.orderedInputs) {
                    Port target = ports.stream().filter(port -> physical(port) && port.canRoute(input.kind)
                            && port.index == input.index).findFirst().orElse(null);
                    if (input.perCraft == 0) {
                        if (input.item != null && target != null && target.items.isEmpty()) {
                            Demand tool = new Demand(input.alternatives, Collections.emptyList(), 0, 0);
                            targets.put(tool, target);
                            tools.add(tool);
                        }
                        continue;
                    }
                    if (target == null) return false;
                    Demand demand = orderedDemand(input, target, rounds);
                    if (demand == null) return false;
                    targets.put(demand, target);
                    (input.item == null ? fluids : items).add(demand);
                }
            } else {
                for (Demand demand : step.machineDemands) {
                    if (demand.requested > 0) {
                        if (rounds < step.crafts) {
                            // Never round down a fractional ingredient or a probabilistic demand.
                            if (demand.requested % step.crafts != 0) return false;
                            demand = new Demand(demand.items, demand.fluids, demand.requested / step.crafts * rounds, 0);
                        }
                        (demand.originalFluid == null ? items : fluids).add(demand);
                    } else if (demand.originalItem != null) {
                        tools.add(demand);
                    }
                }
            }
            if (!satisfy(items, false) || !satisfy(fluids, true)) return false;
            for (Demand tool : tools) {
                if (step.circuits.stream().noneMatch(tool::matches) && virtualMolds.stream().noneMatch(tool::matches)) {
                    suggestTool(tool);
                }
            }
            return true;
        }

        // A reusable tool can be suggested only from stock left after all consumed inputs are covered.
        private void suggestTool(Demand tool) {
            Port target = targets.get(tool);
            if (!accepts(target, false)) return;
            for (Port port : ports) {
                if (!physical(port) || target != null && port != target) continue;
                for (ItemStack stack : port.items) {
                    if (remaining(stack, stack.stackSize) > 0 && tool.matches(stack)) return;
                }
            }
            for (ItemStack stack : carried) {
                if (remaining(stack, stack.stackSize) <= 0 || !tool.matches(stack)) continue;
                if (stack != cursor) toLoad.putIfAbsent(stack, 1L);
                return;
            }
        }

        private Demand orderedDemand(OrderedInput input, Port port, long crafts) {
            if (input.fluid != null) {
                return new Demand(Collections.emptyList(), Collections.singletonList(input.fluid), input.perCraft * crafts, 0);
            }
            ItemStack loaded = port.items.isEmpty() ? null : port.items.get(0);
            List<ItemStack> choices = new ArrayList<>();
            for (ItemStack variant : input.alternatives) {
                if (variant == null || variant.stackSize <= 0) continue;
                if (loaded != null && !NEIClientUtils.areStacksSameTypeCraftingWithNBT(variant, loaded)) continue;
                if (!choices.isEmpty() && choices.get(0).stackSize != variant.stackSize) continue;
                long amount = variant.stackSize * crafts;
                long available = loaded == null ? 0 : remaining(loaded, loaded.stackSize);
                for (ItemStack stack : carried) {
                    if (NEIClientUtils.areStacksSameTypeCraftingWithNBT(variant, stack)) {
                        available += remaining(stack, stack.stackSize);
                    }
                }
                if (available >= amount) choices.add(variant);
            }
            if (choices.isEmpty()) return null;
            long required = choices.get(0).stackSize * crafts;
            return new Demand(choices, Collections.emptyList(), required, 0);
        }

        private long remaining(Object stack, long amount) {
            return amount - used.getOrDefault(stack, 0L) - reserved.getOrDefault(stack, 0L);
        }

        // With no competing inputs the first matching stacks are always optimal.
        private boolean satisfyItem(Demand demand) {
            Port target = targets.get(demand);
            long needed = demand.requested;
            for (Port port : ports) {
                if (!physical(port) || target != null && target != port) continue;
                for (ItemStack stack : port.items) {
                    if (!demand.matches(stack)) continue;
                    long take = Math.min(needed, remaining(stack, stack.stackSize));
                    if (take <= 0) continue;
                    reserved.merge(stack, take, Long::sum);
                    needed -= take;
                    if (needed == 0) return true;
                }
            }
            boolean loading = accepts(target, false);
            for (ItemStack stack : carried) {
                if (!demand.matches(stack) || StackInfo.isFluidDisplayItem(stack)) continue;
                long take = Math.min(needed, remaining(stack, stack.stackSize));
                if (take <= 0) continue;
                reserved.merge(stack, take, Long::sum);
                transfer += take;
                if (loading && stack != cursor) toLoad.merge(stack, take, Long::sum);
                needed -= take;
                if (needed == 0) return true;
            }
            return false;
        }

        private boolean satisfy(List<Demand> demands, boolean fluid) {
            if (demands.isEmpty()) return true;
            if (!fluid && demands.size() == 1) return satisfyItem(demands.get(0));
            List<Supply> supplies = new ArrayList<>();
            List<Port> sources = new ArrayList<>();
            for (Port port : ports) {
                if (!physical(port)) continue;
                if (fluid) {
                    for (FluidStack tank : port.fluids) {
                        sources.add(port);
                        supplies.add(new Supply(null, tank, remaining(tank, tank.amount), false));
                    }
                } else {
                    for (ItemStack stack : port.items) {
                        sources.add(port);
                        supplies.add(new Supply(stack, null, remaining(stack, stack.stackSize), false));
                    }
                }
            }
            List<ItemStack> containers = new ArrayList<>();
            for (ItemStack stack : carried) {
                long count = remaining(stack, stack.stackSize);
                if (count <= 0 || StackInfo.isFluidDisplayItem(stack)) continue;
                if (fluid) {
                    if (!StackInfo.isFluidContainer(stack)) continue;
                    FluidStack content = StackInfo.getFluid(stack);
                    if (content == null || content.amount <= 0) continue;
                    containers.add(stack);
                    supplies.add(new Supply(null, content, count * content.amount, false));
                } else {
                    supplies.add(new Supply(stack, null, count, false));
                }
            }
            Allocation allocation = new Allocation(demands, supplies);
            long[] missing = new long[demands.size()];
            for (int i = 0; i < demands.size(); i++) {
                Demand demand = demands.get(i);
                Port target = targets.get(demand);
                if (target != null) {
                    for (int j = 0; j < sources.size(); j++) {
                        if (sources.get(j) != target) allocation.matches[i][j] = false;
                    }
                }
                long needed = demand.requested;
                missing[i] = sources.isEmpty() ? needed : needed - allocation.satisfy(i, needed, sources.size());
            }
            // Maximize the use of installed alternatives before considering anything in the player's hands.
            for (int i = 0; i < missing.length; i++) {
                if (allocation.satisfy(i, missing[i]) < missing[i]) return false;
            }
            for (int j = 0; j < supplies.size(); j++) {
                Supply supply = supplies.get(j);
                boolean inMachine = j < sources.size();
                long consumed = 0;
                long load = 0;
                for (int i = 0; i < demands.size(); i++) {
                    Demand demand = demands.get(i);
                    long count = allocation.assigned[i][j];
                    consumed += count;
                    if (!inMachine && count > 0) {
                        transfer += count;
                        if (accepts(targets.get(demand), fluid)) load += count;
                    }
                }
                Object source = fluid ? supply.fluid : supply.item;
                if (fluid && !inMachine) {
                    source = containers.get(j - sources.size());
                    consumed = (consumed + supply.fluid.amount - 1) / supply.fluid.amount;
                    load = (load + supply.fluid.amount - 1) / supply.fluid.amount;
                }
                if (consumed > 0) reserved.merge(source, consumed, Long::sum);
                if (load > 0 && source != cursor) toLoad.merge((ItemStack) source, load, Long::sum);
            }
            return true;
        }

        private boolean accepts(Port target, boolean fluid) {
            if (openPort == null) return true;
            if (target != null) return target.pos.equals(openPort);
            int kind = fluid ? MachineSnapshot.FLUID : MachineSnapshot.ITEM;
            for (Port port : ports) {
                if (physical(port) && port.pos.equals(openPort) && port.canRoute(kind)) return true;
            }
            return false;
        }
    }

    private static boolean physical(Port port) {
        return !port.networked && (!port.buffered || port.index == MachineSnapshot.DIRECT_DUAL_INPUT);
    }
}
