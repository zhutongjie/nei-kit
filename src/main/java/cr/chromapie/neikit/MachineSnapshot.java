package cr.chromapie.neikit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import net.minecraft.item.ItemStack;
import net.minecraft.world.ChunkPosition;
import net.minecraftforge.fluids.FluidStack;

final class MachineSnapshot {
    static final int ITEM = 1;
    static final int FLUID = 2;
    static final int BOTH = ITEM | FLUID;
    static final int STOCKING_LOCAL_SLOTS = -2;
    static final int CONTROLLER_SLOT = -3;
    static final int DIRECT_DUAL_INPUT = -4;

    // Only world probes carry the pending outputs. They must never count as input stock.
    final Process process;
    final boolean formed;
    final boolean separated;
    final boolean ordered;
    final int structureVersion;
    final List<ChunkPosition> structure;
    final List<Port> ports;

    MachineSnapshot(boolean formed, boolean separated, List<ChunkPosition> structure, List<Port> ports) {
        this(formed, separated, false, structure, ports);
    }

    MachineSnapshot(boolean formed, boolean separated, boolean ordered, List<ChunkPosition> structure, List<Port> ports) {
        this(formed, separated, ordered, 0, structure, ports);
    }

    MachineSnapshot(boolean formed, boolean separated, boolean ordered, int structureVersion,
            List<ChunkPosition> structure, List<Port> ports) {
        this(formed, separated, ordered, structureVersion, structure, ports, null);
    }

    MachineSnapshot(boolean formed, boolean separated, boolean ordered, int structureVersion,
            List<ChunkPosition> structure, List<Port> ports, Process process) {
        this.process = process;
        this.formed = formed;
        this.separated = separated;
        this.ordered = ordered;
        this.structureVersion = structureVersion;
        this.structure = structure;
        this.ports = ports;
    }

    MachineSnapshot withStructure(List<ChunkPosition> members) {
        return new MachineSnapshot(formed, separated, ordered, structureVersion, members, ports, process);
    }

    MachineSnapshot withOpenItems(ChunkPosition opened, List<ItemStack> items) {
        List<Port> updated = new ArrayList<>(ports.size());
        for (Port port : ports) {
            if (port.pos.equals(opened) && !port.networked && (port.canRoute(ITEM) || port.index == CONTROLLER_SLOT)) {
                List<ItemStack> local = ordered && !items.isEmpty() ? Collections.singletonList(items.get(0)) : items;
                port = new Port(port.pos, port.kinds, port.color, port.buffered, false, port.index, port.fluidSlots,
                        local, port.fluids);
            }
            updated.add(port);
        }
        return new MachineSnapshot(formed, separated, ordered, structureVersion, structure, updated, process);
    }

    boolean sameContents(MachineSnapshot other) {
        if (process == null ? other.process != null : !process.sameContents(other.process)) return false;
        if (formed != other.formed || separated != other.separated || ordered != other.ordered
                || structureVersion != other.structureVersion || ports.size() != other.ports.size()) {
            return false;
        }
        for (int i = 0; i < ports.size(); i++) {
            if (!ports.get(i).sameContents(other.ports.get(i))) {
                return false;
            }
        }
        return true;
    }

    static final class Process {
        final int percent;
        final List<ItemStack> items;
        final List<FluidStack> fluids;

        Process(int percent, List<ItemStack> items, List<FluidStack> fluids) {
            this.percent = percent;
            this.items = items;
            this.fluids = fluids;
        }

        static int progress(boolean active, int elapsed, int duration) {
            if (!active || elapsed < 0 || duration <= 0 || elapsed >= duration) return -1;
            return (int) (100L * elapsed / duration);
        }

        boolean sameContents(Process other) {
            return other != null && percent == other.percent && sameStacks(items, fluids, other.items, other.fluids);
        }
    }

    static final class Port {
        final ChunkPosition pos;
        final int kinds;
        final int color;
        final boolean buffered;
        final boolean networked;
        final int index;
        final int fluidSlots;
        final List<ItemStack> items;
        final List<FluidStack> fluids;

        Port(ChunkPosition pos, int kinds, int color, boolean buffered, List<ItemStack> items, List<FluidStack> fluids) {
            this(pos, kinds, color, buffered, false, -1, 1, items, fluids);
        }

        Port(ChunkPosition pos, int kinds, int color, boolean buffered, boolean networked, int index,
                int fluidSlots, List<ItemStack> items, List<FluidStack> fluids) {
            this.pos = pos;
            this.kinds = kinds;
            this.color = color;
            this.buffered = buffered;
            this.networked = networked;
            this.index = index;
            this.fluidSlots = fluidSlots;
            this.items = items;
            this.fluids = fluids;
        }

        boolean canRoute(int kind) {
            return (kinds & kind) != 0 && (!buffered || index == DIRECT_DUAL_INPUT);
        }

        private boolean sameContents(Port other) {
            if (!pos.equals(other.pos) || kinds != other.kinds || color != other.color || buffered != other.buffered
                    || networked != other.networked || index != other.index || fluidSlots != other.fluidSlots) {
                return false;
            }
            return sameStacks(items, fluids, other.items, other.fluids);
        }
    }

    private static boolean sameStacks(List<ItemStack> items, List<FluidStack> fluids,
            List<ItemStack> otherItems, List<FluidStack> otherFluids) {
        if (items.size() != otherItems.size() || fluids.size() != otherFluids.size()) return false;
        for (int i = 0; i < items.size(); i++) {
            if (!ItemStack.areItemStacksEqual(items.get(i), otherItems.get(i))) return false;
        }
        for (int i = 0; i < fluids.size(); i++) {
            FluidStack fluid = fluids.get(i);
            FluidStack comparison = otherFluids.get(i);
            if (fluid.amount != comparison.amount || !fluid.isFluidEqual(comparison)) return false;
        }
        return true;
    }
}
