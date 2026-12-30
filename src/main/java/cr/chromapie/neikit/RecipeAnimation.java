package cr.chromapie.neikit;

import net.minecraft.item.ItemStack;

import org.lwjgl.opengl.GL11;

import codechicken.nei.guihook.GuiContainerManager;
import codechicken.nei.recipe.Recipe.RecipeId;
import codechicken.nei.recipe.RecipeHandlerRef;
import codechicken.nei.recipe.widget.RecipeWidget;
import codechicken.nei.scroll.GuiHelper;
import codechicken.nei.theme.UIRecipeTexture;

/** NEI owns recipe timing and permutations. The surrounding panel owns the title and scale. */
final class RecipeAnimation {
    final RecipeId id;
    private RecipeHandlerRef ref;
    private RecipeWidget widget;
    private long updated;
    private Frame frame;
    private int viewportWidth;
    private int viewportHeight;
    private int recipeWidth;
    private int recipeHeight;

    RecipeAnimation(RecipeId id) {
        this.id = id;
        try {
            ref = RecipeHandlerRef.of(id);
            if (ref == null) return;
            widget = new RecipeWidget(ref);
            widget.showAsWidget(true);
            widget.setLocation(0, 0);
            widget.update();
        } catch (RuntimeException failure) {
            disable(failure);
        }
    }

    private void disable(RuntimeException failure) {
        widget = null;
        Diagnostics.failure("Preview machine=" + id.getHandlerName(), failure);
        NeiKit.LOG.warn("Cannot show NEI animation for {}", id.getHandlerName(), failure);
    }

    boolean available() {
        return widget != null && widget.w > 0 && widget.h > 0;
    }

    String machine() {
        return ref.handler.getRecipeName();
    }

    // Update before measuring. Some NEI handlers change height when their inputs cycle.
    void advance(long now) {
        if (widget == null || now >= updated && now - updated < 50) return;
        updated = now;
        try {
            ref.handler.onUpdate();
            widget.update();
        } catch (RuntimeException failure) {
            disable(failure);
        }
    }

    float scale(int width, int height) {
        return available() ? Frame.scale(widget.w, widget.h, width, height) : 0;
    }

    Frame fit(int width, int height) {
        if (!available()) return null;
        if (width != viewportWidth || height != viewportHeight || recipeWidth != widget.w || recipeHeight != widget.h) {
            viewportWidth = width;
            viewportHeight = height;
            recipeWidth = widget.w;
            recipeHeight = widget.h;
            frame = Frame.fit(recipeWidth, recipeHeight, width, height);
        }
        return frame;
    }

    static final class Frame {
        final int width;
        final int height;
        final float scale;

        private Frame(int width, int height, float scale) {
            this.width = width;
            this.height = height;
            this.scale = scale;
        }

        static float scale(int naturalWidth, int naturalHeight, int width, int height) {
            if (naturalWidth <= 0 || naturalHeight <= 0 || width <= 0 || height <= 0) return 0;
            return Math.min(1F, Math.min((float) width / naturalWidth, (float) height / naturalHeight));
        }

        static Frame fit(int naturalWidth, int naturalHeight, int width, int height) {
            float scale = scale(naturalWidth, naturalHeight, width, height);
            // A scaled slot smaller than six GUI pixels no longer leaves room for its amount.
            if (scale < 1F / 3) return null;
            return new Frame(Math.min(width, (int) Math.ceil(naturalWidth * scale)),
                    Math.min(height, (int) Math.ceil(naturalHeight * scale)), scale);
        }

        int local(int coordinate, int origin) {
            return (int) Math.floor((coordinate - origin) / scale);
        }

        boolean contains(int x, int y, int mouseX, int mouseY) {
            return mouseX >= x && mouseY >= y && mouseX < x + width && mouseY < y + height;
        }
    }

    ItemStack stack(Frame frame, int x, int y, int mouseX, int mouseY) {
        if (!available() || !frame.contains(x, y, mouseX, mouseY)) return null;
        try {
            return widget.getStackMouseOver(frame.local(mouseX, x), frame.local(mouseY, y));
        } catch (RuntimeException failure) {
            disable(failure);
            return null;
        }
    }

    void draw(Frame frame, int x, int y, int mouseX, int mouseY) {
        if (!available()) return;
        boolean hover = frame.contains(x, y, mouseX, mouseY);
        int localX = hover ? frame.local(mouseX, x) : -1;
        int localY = hover ? frame.local(mouseY, y) : -1;
        GL11.glPushMatrix();
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        try {
            GuiContainerManager.enable2DRender();
            GL11.glColor4f(1, 1, 1, 1);
            GL11.glTranslatef(x, y, 0);
            GL11.glScalef(frame.scale, frame.scale, 1);
            GuiHelper.useScissor(0, 0, widget.w, widget.h, () -> {
                // Crop the tooltip border, keeping the active NEI theme behind the recipe.
                UIRecipeTexture.WIDGET.draw(-5, -5, widget.w + 10, widget.h + 10);
                widget.draw(localX, localY);
            });
        } catch (RuntimeException failure) {
            disable(failure);
        } finally {
            GL11.glPopAttrib();
            GL11.glPopMatrix();
        }
    }
}
