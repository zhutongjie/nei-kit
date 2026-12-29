package cr.chromapie.neikit;

import java.awt.Rectangle;
import java.util.List;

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

/** Shares the left side with bookmarks in the inventory and replaces them at matching machines. */
public final class MachineRecipePanel extends Widget {
    // NEI draws lower z first and checks input in the opposite order.
    static final int BACKGROUND_LAYER = Integer.MIN_VALUE;
    private static MachineRecipePanel active;
    private static boolean inventoryPreview;
    private final RecipeAnimation animation;
    private RecipeAnimation.Frame frame;
    private static final int PAD = 4;
    private int header;
    private String machine;
    private String product;
    private String rounds;
    private String page;
    private int accent;
    private Plan.Step displayed;
    private long displayedRounds;
    private static final Rotation rotation = new Rotation();
    private static int lastWindow = -1;

    static void reset() {
        inventoryPreview = false;
        active = null;
        lastWindow = -1;
        rotation.batch = null;
        rotation.first = null;
    }

    static final class Rotation {
        private List<Plan.Step> batch;
        private RecipeId first;
        private int index;
        private long next;
        private long pausedAt = -1;

        private boolean changed(List<Plan.Step> steps) {
            List<Plan.Step> previous = batch;
            batch = steps;
            if (previous == steps) return false;
            if (previous == null || steps.size() != previous.size()) return true;
            for (int i = 0; i < steps.size(); i++) {
                if (!steps.get(i).recipeId.equals(previous.get(i).recipeId)) return true;
            }
            return false;
        }

        int select(List<Plan.Step> steps, long now, boolean reset) {
            boolean changed = changed(steps);
            return select(steps.get(0).recipeId, Settings.rotateBatch ? steps.size() : 1, now, reset || changed);
        }

        int select(RecipeId current, int size, long now, boolean reset) {
            if (reset || !current.equals(first) || index >= size || size == 1) {
                first = current;
                index = 0;
                next = now + interval();
            } else if (pausedAt >= 0) {
                next += Math.max(0, now - pausedAt);
            } else if (now >= next) {
                index = (index + 1) % size;
                next = now + interval();
            }
            pausedAt = -1;
            return index;
        }

        private long interval() {
            return Settings.rotationSeconds * 1000L;
        }

        void pause(long now) {
            if (pausedAt < 0) pausedAt = now;
        }

        int progress(long now, int width) {
            long remaining = next - (pausedAt >= 0 ? pausedAt : now);
            return (int) (width * Math.max(0, Math.min(interval(), interval() - remaining)) / interval());
        }
    }

    static int headerHeight(int fontHeight) {
        return 2 * fontHeight + 2 * PAD + 2;
    }

    private MachineRecipePanel(RecipeId id) {
        z = BACKGROUND_LAYER;
        animation = new RecipeAnimation(id);
    }

    private static boolean prepare(GuiContainer gui, List<Plan.Step> steps, boolean inventory) {
        if (steps.isEmpty()) return false;
        int window = gui.inventorySlots.windowId;
        long now = Minecraft.getSystemTime();
        boolean reset = window != lastWindow;
        int index = rotation.select(steps, now, reset);
        Plan.Step step = steps.get(index);
        long rounds = inventory ? step.carriedCrafts : InputHints.machineRounds(step);
        if (rounds <= 0) return false;
        if (reset || active == null || !step.recipeId.equals(active.animation.id)) {
            active = new MachineRecipePanel(step.recipeId);
        }
        lastWindow = window;
        active.animation.advance(now);
        if (!active.animation.available()) return false;
        if (active.displayed != step || active.displayedRounds != rounds || active.groupSize != steps.size()
                || active.index != index) {
            active.displayed = step;
            active.displayedRounds = rounds;
            active.groupSize = steps.size();
            active.index = index;
            active.page = steps.size() > 1 ? (index + 1) + "/" + steps.size() : "";
            active.product = step.items.get(0).name;
            active.rounds = HudOverlay.rounds(rounds, step.crafts);
            active.machine = step.handler.isEmpty() ? (step.circuitSuffix + " " + active.animation.machine()).trim()
                    : step.machineLabel();
            active.accent = step.recipeColor != 0 ? step.recipeColor : HudOverlay.ACCENT;
        }
        active.header = headerHeight(gui.mc.fontRenderer.FONT_HEIGHT);
        return true;
    }

    private int groupSize;
    private int index;

    // Leave NEI's grid, page count, group columns and footer controls untouched.
    static Rectangle freeRows(int left, int top, int columns, int rows, int usedRows, int slot, int bottom) {
        if (slot <= 0 || columns <= 0 || usedRows < 0 || usedRows >= rows) return null;
        int start = top + usedRows * slot + 2;
        int available = Math.min(bottom, top + rows * slot) - start - 2;
        return available < headerHeight(9) + slot ? null : new Rectangle(left, start, columns * slot, available);
    }

    public static void installInventory(GuiContainer gui, boolean bookmarksVisible) {
        inventoryPreview = false;
        if (!Settings.inventoryPreview) return;
        Plan plan = InputHints.inventoryPlan(gui);
        if (plan == null) return;
        if (!plan.canPreview()) {
            reset();
            return;
        }
        if (!prepare(gui, plan.focusedBatch, true)) return;
        int left = (gui.width - 176) / 2;
        int bottom = gui.height - 46;
        if (!bookmarksVisible) {
            if (active.place(gui, new Rectangle(2, 22, left - 6, bottom - 22))) return;
        } else if (LayoutManager.bookmarkPanel != null) {
            Widget panel = LayoutManager.bookmarkPanel;
            int margin = panel.x + panel.w + 3;
            Rectangle side = new Rectangle(margin, 22, left - margin - 2, bottom - 22);
            Rectangle below = null;
            BookmarkGrid grid = LayoutManager.bookmarkPanel.getGrid();
            if (grid != null && grid.getColumns() > 0 && grid.getRows() > 0) {
                Rectangle4i first = grid.getSlotRect(0, 0);
                int used = grid.getMask().isEmpty() ? 0 : grid.getLastRowIndex() + 1;
                below = freeRows(first.x, first.y, grid.getColumns(), grid.getRows(), used,
                        ItemsGrid.SLOT_SIZE, bottom);
            }
            // Prefer the larger usable animation. An open overlay can still veto that spot.
            boolean sideFirst = active.scaleIn(side) > active.scaleIn(below);
            if (active.place(gui, sideFirst ? side : below) || active.place(gui, sideFirst ? below : side)) return;
        }
        // A full page leaves no safe space on the left. Use the strip above the player inventory.
        active.place(gui, new Rectangle(left, 2, 176, (gui.height - 166) / 2 - 4));
    }

    private float scaleIn(Rectangle space) {
        return space == null || space.width < 72 ? 0 : animation.scale(space.width - 2, space.height - header - 1);
    }

    private boolean place(GuiContainer gui, Rectangle space) {
        if (space == null || !fit(space.x, space.y, space.width, space.height)) return false;
        if (GuiInfo.hideItemPanelSlot(gui, bounds())) {
            y = space.y;
            if (GuiInfo.hideItemPanelSlot(gui, bounds())) {
                y = space.y + space.height - h;
                if (GuiInfo.hideItemPanelSlot(gui, bounds())) return false;
            }
        }
        inventoryPreview = gui instanceof net.minecraft.client.gui.inventory.GuiInventory;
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
        if (area == null || InputHints.inventoryPlan(gui) != null) return false;
        List<Plan.Step> steps = InputHints.machineBatch(gui);
        if (steps.isEmpty()) {
            reset();
            return false;
        }
        return prepare(gui, steps, false) && active.place(gui, new Rectangle(area.x, area.y, area.w, area.h));
    }

    private boolean fit(int left, int top, int width, int height) {
        if (width < 72) return false;
        frame = animation.fit(width - 2, height - header - 1);
        if (frame == null) return false;
        w = Math.min(width, Math.max(128, frame.width + 2));
        h = header + frame.height + 1;
        x = left + (width - w) / 2;
        y = top + (height - h) / 2;
        return true;
    }

    private int recipeX() {
        return x + (w - frame.width) / 2;
    }

    @Override
    public boolean handleClick(int mouseX, int mouseY, int button) {
        // A click outside the container with a carried stack would drop it on the ground.
        Minecraft mc = Minecraft.getMinecraft();
        return mc.thePlayer != null && mc.thePlayer.inventory.getItemStack() != null;
    }

    @Override
    public List<String> handleTooltip(int mouseX, int mouseY, List<String> lines) {
        if (contains(mouseX, mouseY) && mouseY < y + header) {
            lines.add(machine);
            lines.add(product + "  " + rounds);
            if (Settings.showReusableItems) {
                for (ItemStack tool : displayed.reusable) {
                    lines.add(net.minecraft.client.resources.I18n.format("neikit.setup.reusable", tool.getDisplayName()));
                }
            }
        }
        return lines;
    }

    @Override
    public ItemStack getStackMouseOver(int mouseX, int mouseY) {
        return animation.stack(frame, recipeX(), y + header, mouseX, mouseY);
    }

    @Override
    public void draw(int mouseX, int mouseY) {
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        try {
            Gui.drawRect(x, y, x + w, y + h, HudOverlay.PANEL);
            Gui.drawRect(x, y, x + w, y + header, HudOverlay.BAND);
            Gui.drawRect(x, y, x + w, y + 1, 0xFF000000 | accent);
            if (Settings.rotateBatch && groupSize > 1) {
                long now = Minecraft.getSystemTime();
                if (contains(mouseX, mouseY)) rotation.pause(now);
                int filled = rotation.progress(now, w);
                Gui.drawRect(x, y + header - 1, x + w, y + header, 0xFF395367);
                if (filled > 0) Gui.drawRect(x, y + header - 1, x + filled, y + header, 0xFF000000 | HudOverlay.ACCENT);
            }
            FontRenderer font = Minecraft.getMinecraft().fontRenderer;
            int right = x + w - PAD;
            int left = x + PAD;
            int top = y + PAD;
            int pageWidth = page.isEmpty() ? 0 : font.getStringWidth(page) + PAD;
            HudOverlay.text(font, machine, left, top, right - left - pageWidth, HudOverlay.TEXT);
            if (!page.isEmpty()) font.drawStringWithShadow(page, right - pageWidth + PAD, top, HudOverlay.ACCENT);
            top += font.FONT_HEIGHT + 2;
            int amount = Math.min(font.getStringWidth(rounds), w - 2 * PAD - 18);
            HudOverlay.text(font, product, left, top, right - left - amount - PAD, HudOverlay.MUTED);
            HudOverlay.text(font, rounds, right - amount, top, amount,
                    displayedRounds < displayed.crafts ? HudOverlay.PARTIAL : HudOverlay.READY);
            animation.draw(frame, recipeX(), y + header, mouseX, mouseY);
        } finally {
            GL11.glPopAttrib();
        }
    }
}
