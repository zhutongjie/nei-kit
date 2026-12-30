package cr.chromapie.neikit.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;

import codechicken.nei.bookmark.BookmarkItem;
import cr.chromapie.neikit.MaterialChain;

/** Apply the same physical cell rule to NEI's own tree, missing-items tooltip and regular pulls. */
@Mixin(value = BookmarkItem.class, remap = false)
abstract class BookmarkFluidMixin {
    @ModifyReturnValue(method = "containsItems", at = @At("RETURN"))
    private boolean neikit$matchIngredientForm(boolean matched, BookmarkItem input) {
        if (!matched || input.type != BookmarkItem.BookmarkItemType.INGREDIENT) return matched;
        BookmarkItem source = (BookmarkItem) (Object) this;
        // NEI Kit snapshots and storage entries perform this check in their own overrides.
        return source.getClass() != BookmarkItem.class || MaterialChain.matchesForm(source, input);
    }
}
