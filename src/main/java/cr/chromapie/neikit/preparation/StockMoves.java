package cr.chromapie.neikit.preparation;

import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.ItemStack;

import codechicken.nei.NEIServerUtils;

public final class StockMoves {
    // Backhand appends the offhand after the hotbar and three inventory rows.
    private static final int PLAYER_STORAGE_SLOTS = 36;

    private StockMoves() {}

    static boolean sameItem(ItemStack a, ItemStack b) {
        return a != null && b != null && a.isItemEqual(b) && ItemStack.areItemStackTagsEqual(a, b);
    }

    // AE2 prefetches before crafting and sends unused refills to ME storage.
    static boolean needsRefill(ItemStack current) {
        if (current == null) return true;
        return current.stackSize == 1 && (!current.getItem().hasContainerItem(current)
                || current.getItem().doesContainerItemLeaveCraftingGrid(current));
    }

    static int limit(ItemStack stack) {
        return Math.min(64, stack.getMaxStackSize());
    }

    public static boolean fits(ItemStack[] inventory, codechicken.nei.ItemStackAmount materials) {
        ItemStack[] snapshot = inventory.clone();
        for (ItemStack stack : materials.values()) {
            if (!StockMoves.storeInPlayer(snapshot, stack, 64)) return false;
        }
        return true;
    }

    static int playerRoom(ItemStack[] slots, ItemStack stack, int inventoryLimit) {
        int count = 0;
        int limit = Math.min(inventoryLimit, limit(stack));
        int end = Math.min(slots.length, PLAYER_STORAGE_SLOTS);
        for (int i = 0; i < end; i++) {
            ItemStack current = slots[i];
            if (current == null) {
                count += limit;
            } else if (sameItem(stack, current)) {
                count += Math.max(0, limit - current.stackSize);
            }
        }
        return count;
    }

    static int playerRoom(InventoryPlayer inventory, ItemStack stack) {
        return playerRoom(inventory.mainInventory, stack, inventory.getInventoryStackLimit());
    }

    /** Inserts into a snapshot without mutating any of the stack objects shared with the real inventory. */
    static boolean storeInPlayer(ItemStack[] slots, ItemStack stack, int inventoryLimit) {
        int remaining = stack.stackSize;
        int limit = Math.min(inventoryLimit, limit(stack));
        int end = Math.min(slots.length, PLAYER_STORAGE_SLOTS);
        for (int i = 0; i < end && remaining > 0; i++) {
            ItemStack current = slots[i];
            if (sameItem(stack, current) && current.stackSize < limit) {
                int count = Math.min(remaining, limit - current.stackSize);
                slots[i] = copyWithCount(current, current.stackSize + count);
                remaining -= count;
            }
        }
        for (int i = 0; i < end && remaining > 0; i++) {
            if (slots[i] == null) {
                int count = Math.min(remaining, limit);
                slots[i] = copyWithCount(stack, count);
                remaining -= count;
            }
        }
        return remaining == 0;
    }

    static ItemStack copyWithCount(ItemStack stack, int count) {
        ItemStack copy = stack.copy();
        copy.stackSize = count;
        return copy;
    }

    static ItemStack reserveIngredient(ItemStack[] staged, ItemStack[] grid, ItemStack[] player, ItemStack want,
            int amount, boolean stagingFirst) {
        if (stagingFirst) {
            ItemStack selected = take(staged, want, null, amount);
            selected = take(grid, want, selected, amount);
            return take(player, want, selected, amount);
        }
        // A full bag may need to free a slot for the old grid or the crafted output.
        ItemStack selected = take(grid, want, null, amount);
        selected = take(player, want, selected, amount);
        return take(staged, want, selected, amount);
    }

    private static ItemStack take(ItemStack[] source, ItemStack want, ItemStack selected, int amount) {
        for (int i = 0; i < source.length && (selected == null || selected.stackSize < amount); i++) {
            ItemStack current = source[i];
            if (current == null || current.stackSize <= 0 || (selected == null
                    ? !NEIServerUtils.areStacksSameTypeCraftingWithNBT(want, current)
                    : !sameItem(selected, current))) continue;
            int count = Math.min(current.stackSize, amount - (selected == null ? 0 : selected.stackSize));
            if (selected == null) selected = copyWithCount(current, count);
            else selected.stackSize += count;
            source[i] = count == current.stackSize ? null : copyWithCount(current, current.stackSize - count);
        }
        return selected;
    }

    static void putInPlayer(InventoryPlayer inventory, ItemStack remainder) {
        int count = Math.min(remainder.stackSize, playerRoom(inventory, remainder));
        if (count > 0) {
            storeInPlayer(inventory.mainInventory, copyWithCount(remainder, count), inventory.getInventoryStackLimit());
            inventory.markDirty();
            remainder.stackSize -= count;
        }
    }

    static boolean dropOverflow(EntityPlayer player, ItemStack stack) {
        if (player.worldObj.isRemote) return true;
        EntityItem item = new EntityItem(player.worldObj, player.posX, player.posY + player.getEyeHeight() - 0.3,
                player.posZ, stack.copy());
        item.delayBeforeCanPickup = 40;
        return player.worldObj.spawnEntityInWorld(item);
    }

    static void giveOrDrop(EntityPlayer player, ItemStack stack) {
        putInPlayer(player.inventory, stack);
        if (stack.stackSize > 0) dropOverflow(player, stack);
    }

    static boolean reorder(ItemStack[] inventory, int[] order, ItemStack[] expected, int[] counts) {
        if (order.length != 27 || expected.length != 27 || inventory.length < 36
                || counts != null && counts.length != 27) return false;
        int[] left = new int[27];
        ItemStack[] sorted = new ItemStack[27];
        for (int i = 0; i < left.length; i++) {
            ItemStack stack = inventory[9 + i];
            if (!ItemStack.areItemStacksEqual(stack, expected[i])) return false;
            if (stack != null) left[i] = stack.stackSize;
        }
        for (int i = 0; i < order.length; i++) {
            int source = order[i];
            if (source < 0 || source >= left.length) return false;
            ItemStack original = inventory[9 + source];
            if (original == null) {
                if (counts != null && counts[i] != 0) return false;
                continue;
            }
            int count = counts == null ? original.stackSize : counts[i];
            if (count <= 0 || count > left[source]) return false;
            left[source] -= count;
            sorted[i] = count == original.stackSize ? original : original.copy();
            sorted[i].stackSize = count;
        }
        // Commit only after every source stack has been accounted for exactly.
        for (int remaining : left) if (remaining != 0) return false;
        System.arraycopy(sorted, 0, inventory, 9, sorted.length);
        return true;
    }
}
