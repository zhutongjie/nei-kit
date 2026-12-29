package cr.chromapie.neikit;

import java.util.Arrays;

import net.minecraft.item.ItemStack;

import codechicken.nei.ItemStackAmount;

/** The only slots common to recipe planning, withdrawal and a machine's player inventory. */
public final class Backpack {
    public static final int HOTBAR = 9;
    public static final int SIZE = 36;

    private Backpack() {}

    public static int size(ItemStack[] inventory) {
        return Math.min(SIZE, inventory.length);
    }

    public static ItemStackAmount count(ItemStack[] inventory) {
        return ItemStackAmount.of(Arrays.asList(inventory).subList(0, size(inventory)));
    }
}
