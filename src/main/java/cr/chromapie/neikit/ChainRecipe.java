package cr.chromapie.neikit;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import net.minecraft.item.ItemStack;

import codechicken.nei.bookmark.BookmarkItem;
import codechicken.nei.recipe.Recipe.RecipeId;
import codechicken.nei.recipe.StackInfo;

/**
 * NEI hashes recipes by handler and ingredient count. A large group of recipes for one
 * machine can therefore compare the same NBT thousands of times per calculation.
 * Keep NEI's hash for lookups from ordinary bookmarks. Use a second, local rejection
 * test only between snapshots, leaving every possible match to NEI itself.
 */
final class ChainRecipe extends RecipeId {
    private final int neiHash;
    private final int inputHash;

    private ChainRecipe(RecipeId recipe) {
        super(recipe.getResult(), recipe.getHandlerName(), recipe.getIngredients());
        neiHash = super.hashCode();
        inputHash = hashInputs(this);
    }

    private static int hashInputs(RecipeId recipe) {
        int hash = 1;
        for (ItemStack input : recipe.getIngredients()) {
            hash = 31 * hash + stackHash(input);
        }
        return hash;
    }

    static int colorSeed(RecipeId recipe) {
        int inputs = recipe instanceof ChainRecipe ? ((ChainRecipe) recipe).inputHash : hashInputs(recipe);
        return 31 * recipe.hashCode() + inputs;
    }

    // Fluid display items use isFluidEqual, independent of amount or display NBT.
    private static int stackHash(ItemStack input) {
        return input == null || StackInfo.isFluidDisplayItem(input) ? 0
                : Objects.hashCode(StackInfo.itemStackToNBT(input, false));
    }

    // NEI's bookmark hash omits the physical stack. Keep its equality contract even for
    // externally supplied keys and preserve the discriminator when NEI adjusts quantities.
    static final class Entry extends BookmarkItem {
        private final int stackHash;
        private final int neiHash;

        Entry(BookmarkItem original) {
            this(original, original.multiplier, original.recipeId, stackHash(original.itemStack));
        }

        private Entry(BookmarkItem original, long count, RecipeId recipe, int hash) {
            super(original.groupId, count, original.factor, original.chance, original.itemStack,
                    original.permutations, recipe, original.type);
            stackHash = hash;
            neiHash = super.hashCode();
        }

        @Override
        public BookmarkItem copyWithMultiplier(long multiplier) {
            return new Entry(this, multiplier, recipeId, stackHash);
        }

        @Override
        public int hashCode() {
            return neiHash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (other instanceof Entry && stackHash != ((Entry) other).stackHash) return false;
            return super.equals(other);
        }
    }

    static List<BookmarkItem> snapshot(List<BookmarkItem> items) {
        if (items.isEmpty()) return items;
        Map<RecipeId, RecipeId> recipes = new IdentityHashMap<>();
        List<BookmarkItem> result = new ArrayList<>(items.size());
        for (BookmarkItem item : items) {
            if (item.recipeId == null || item.recipeId.getClass() != RecipeId.class) {
                result.add(item);
            } else {
                RecipeId recipe = recipes.computeIfAbsent(item.recipeId, original -> {
                    ChainRecipe indexed = new ChainRecipe(original);
                    // Custom NEI converters may not preserve a recipe through normalization.
                    return original.equals(indexed) ? indexed : original;
                });
                result.add(new Entry(item, item.multiplier, recipe, stackHash(item.itemStack)));
            }
        }
        return result;
    }

    @Override
    public int hashCode() {
        return neiHash;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (other instanceof ChainRecipe && inputHash != ((ChainRecipe) other).inputHash) return false;
        return super.equals(other);
    }
}
