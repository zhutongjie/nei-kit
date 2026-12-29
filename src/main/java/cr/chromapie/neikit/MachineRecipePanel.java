package cr.chromapie.neikit;

import java.awt.Rectangle;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.item.ItemStack;

import org.lwjgl.opengl.GL11;

import codechicken.lib.vec.Rectangle4i;
import codechicken.nei.ItemsGrid;
import codechicken.nei.bookmark.BookmarkGrid;
import codechicken.nei.LayoutManager;
import codechicken.nei.Widget;
import codechicken.nei.api.GuiInfo;
import codechicken.nei.recipe.Recipe.RecipeId;
import codechicken.nei.recipe.RecipeHandlerRef;
import codechicken.nei.recipe.widget.RecipeWidget;
import codechicken.nei.scroll.GuiHelper;

/** Shares the left side with bookmarks in the inventory and replaces them at matching machines. */
public final class MachineRecipePanel extends Widget {
    // NEI draws lower z first and checks input in the opposite order.
    static final int BACKGROUND_LAYER = Integer.MIN_VALUE;
    private static MachineRecipePanel active;
    private static boolean inventoryPreview;
    private final RecipeId id;
    private final RecipeHandlerRef ref;
    private final RecipeWidget recipe;
    static final int HEADER = 14;
    private String machine;
    private String batchLabel;
    private static final Rotation rotation = new Rotation();
    private static int lastWindow = -1;

    static final class Rotation {
        private RecipeId first;
        private int index;
        private long next;

        int select(RecipeId current, int size, long now, boolean reset) {
            if (reset || !current.equals(first) || index >= size || size == 1) {
                first = current;
                index = 0;
                next = now + Settings.rotationSeconds * 1000L;
            } else if (now >= next) {
                index = (index + 1) % size;
                next = now + Settings.rotationSeconds * 1000L;
            }
            return index;
        }

        void pause(long now) {
            next = now + Settings.rotationSeconds * 1000L;
        }
    }

    private int header() {
        return batchLabel == null ? HEADER : HEADER + 12;
    }
    private float scale;

    private MachineRecipePanel(RecipeId id, RecipeHandlerRef ref) {
        z = BACKGROUND_LAYER;
        this.id = id;
        this.ref = ref;
        recipe = new RecipeWidget(ref);
        recipe.showAsWidget(true);
        recipe.setLocation(0, 0);
        recipe.update(); // Recompute height after enabling widget mode for handlers with vertical overflow.
    }

    private static boolean prepare(GuiContainer gui, Plan plan) {
        if (plan == null) {
            active = null;
            return false;
        }
        int window = gui.inventorySlots.windowId;
        int size = Settings.rotateBatch ? plan.focusedBatch.size() : 1;
        int index = rotation.select(plan.preview, size, Minecraft.getSystemTime(), window != lastWindow);
        lastWindow = window;
        Plan.Step step = plan.focusedBatch.get(index);
        RecipeId selected = step.recipeId;
        if (active == null || !selected.equals(active.id)) {
            RecipeHandlerRef ref = RecipeHandlerRef.of(selected);
            if (ref == null) return false;
            active = new MachineRecipePanel(selected, ref);
        }
        active.batchLabel = size > 1 ? (index + 1) + "/" + size + "  ×" + step.roundLabel() + "  " + step.items.get(0).name : null;
        String name = step.handler.isEmpty() ? active.ref.handler.getRecipeName() : step.handler;
        active.machine = step.circuitSuffix.isEmpty() ? name : step.circuitSuffix + " " + name;
        return active.recipe.w > 0 && active.recipe.h > 0;
    }

    // Leave NEI's grid, page count, group columns and footer controls untouched.
    static Rectangle freeRows(int left, int top, int columns, int rows, int usedRows, int slot, int bottom) {
        if (slot <= 0 || columns <= 0 || usedRows < 0 || usedRows >= rows) return null;
        int start = top + usedRows * slot + 2;
        int available = Math.min(bottom, top + rows * slot) - start - 2;
        return available < HEADER + slot ? null : new Rectangle(left, start, columns * slot, available);
    }

    public static void installInventory(GuiContainer gui, boolean bookmarksVisible) {
        inventoryPreview = false;
        if (!Settings.inventoryPreview) return;
        Plan plan = InputHints.inventoryPlan(gui);
        if (plan == null || !plan.canPreview() || !prepare(gui, plan)) return;
        int left = (gui.width - 176) / 2;
        int bottom = gui.height - 46;
        if (!bookmarksVisible) {
            if (active.place(gui, new Rectangle(2, 22, left - 6, bottom - 22))) return;
        } else if (LayoutManager.bookmarkPanel != null) {
            Widget panel = LayoutManager.bookmarkPanel;
            int margin = panel.x + panel.w + 3;
            if (left - margin >= 72 && active.place(gui, new Rectangle(margin, 22, left - margin - 2, bottom - 22))) return;
            BookmarkGrid grid = LayoutManager.bookmarkPanel.getGrid();
            if (grid != null && grid.getColumns() > 0 && grid.getRows() > 0) {
                Rectangle4i first = grid.getSlotRect(0, 0);
                int used = grid.getMask().isEmpty() ? 0 : grid.getLastRowIndex() + 1;
                Rectangle space = freeRows(first.x, first.y, grid.getColumns(), grid.getRows(), used,
                        ItemsGrid.SLOT_SIZE, bottom);
                if (space != null && active.place(gui, space)) return;
            }
        }
        // A full page leaves no safe space on the left. Use the strip above the player inventory.
        active.place(gui, new Rectangle(left, 2, 176, (gui.height - 166) / 2 - 4));
    }

    private boolean place(GuiContainer gui, Rectangle space) {
        if (!fit(space.x, space.y, space.width, space.height)) return false;
        if (GuiInfo.hideItemPanelSlot(gui, bounds())) {
            y = space.y;
            if (GuiInfo.hideItemPanelSlot(gui, bounds())) {
                y = space.y + space.height - h;
                if (GuiInfo.hideItemPanelSlot(gui, bounds())) return false;
            }
        }
        inventoryPreview = true;
        LayoutManager.addWidget(this);
        return true;
    }

    public static boolean overInventoryPreview(int mouseX, int mouseY) {
        return inventoryPreview && Minecraft.getMinecraft().currentScreen instanceof net.minecraft.client.gui.inventory.GuiInventory
                && active != null && active.contains(mouseX, mouseY);
    }

    public static boolean replaceMachineBookmarks(GuiContainer gui) {
        if (!Settings.machinePreview) return false;
        Widget area = LayoutManager.bookmarkPanel;
        Plan plan = InputHints.matchingPlan(gui);
        if (area == null || InputHints.inventoryPlan(gui) != null || !InputHints.machinePreviewReady(plan) || !prepare(gui, plan)
                || !active.fit(area.x, area.y, area.w, area.h) || GuiInfo.hideItemPanelSlot(gui, active.bounds())) {
            return false;
        }
        LayoutManager.addWidget(active);
        return true;
    }

    private boolean fit(int left, int top, int width, int height) {
        if (width <= 0 || height <= header() || recipe.w <= 0 || recipe.h <= 0) return false;
        scale = Math.min(1F, Math.min((float) width / recipe.w, (float) (height - header()) / recipe.h));
        w = (int) Math.ceil(recipe.w * scale);
        h = header() + (int) Math.ceil(recipe.h * scale);
        x = left + (width - w) / 2;
        y = top + (height - h) / 2;
        return true;
    }

    @Override
    public void update() {
        ref.handler.onUpdate();
        recipe.update();
    }

    static int local(int coordinate, int origin, float scale) {
        return (int) Math.floor((coordinate - origin) / scale);
    }

    @Override
    public boolean handleClick(int mouseX, int mouseY, int button) {
        // A click outside the container with a carried stack would drop it on the ground.
        Minecraft mc = Minecraft.getMinecraft();
        return mc.thePlayer != null && mc.thePlayer.inventory.getItemStack() != null;
    }

    @Override
    public java.util.List<String> handleTooltip(int mouseX, int mouseY, java.util.List<String> lines) {
        if (contains(mouseX, mouseY) && mouseY < y + header()) {
            lines.add(machine);
            if (batchLabel != null) lines.add(batchLabel);
        }
        return lines;
    }

    @Override
    public ItemStack getStackMouseOver(int mouseX, int mouseY) {
        return contains(mouseX, mouseY) && mouseY >= y + header()
                ? recipe.getStackMouseOver(local(mouseX, x, scale), local(mouseY, y + header(), scale)) : null;
    }

    @Override
    public void draw(int mouseX, int mouseY) {
        GL11.glPushMatrix();
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        try {
            Gui.drawRect(x, y, x + w, y + header(), 0xF0161D2A);
            FontRenderer font = Minecraft.getMinecraft().fontRenderer;
            if (batchLabel != null) {
                if (contains(mouseX, mouseY)) rotation.pause(Minecraft.getSystemTime());
                String batch = HudOverlay.fit(font, batchLabel, w - 4);
                font.drawStringWithShadow(batch, x + (w - font.getStringWidth(batch)) / 2, y + HEADER, 0x73FFAE);
            }
            String title = HudOverlay.fit(font, machine, w - 4);
            font.drawStringWithShadow(title, x + (w - font.getStringWidth(title)) / 2,
                    y + (HEADER - font.FONT_HEIGHT) / 2, 0xFFE09A);
            Gui.drawRect(x, y + header(), x + w, y + h, 0xFFCCCCCC);
            GL11.glTranslatef(x, y + header(), 0);
            GL11.glScalef(scale, scale, 1);
            GuiHelper.useScissor(0, 0, recipe.w, recipe.h,
                    () -> recipe.draw(local(mouseX, x, scale), local(mouseY, y + header(), scale)));
        } finally {
            GL11.glPopAttrib();
            GL11.glPopMatrix();
        }
    }
}
