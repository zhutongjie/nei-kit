package cr.chromapie.neikit;

import java.awt.Rectangle;
import java.util.List;
import java.util.function.Consumer;

import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.item.ItemStack;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.widget.sizer.Area;
import com.cleanroommc.modularui.widgets.slot.ItemSlot;
import com.cleanroommc.modularui.widgets.slot.ModularSlot;
import com.gtnewhorizons.modularui.api.screen.ModularWindow;
import com.gtnewhorizons.modularui.common.internal.wrapper.BaseSlot;
import com.gtnewhorizons.modularui.common.internal.wrapper.ModularGui;
import com.gtnewhorizons.modularui.common.widget.SlotWidget;

/** Chest covers store spare tools. Their slots are never part of the machine's material allocation. */
final class CoverHints {
    private CoverHints() {}

    static boolean isChest(String name) {
        // CoverBaseGui appends the side, e.g. cover.chest.NORTH.
        return "cover.chest".equals(name) || name != null && name.startsWith("cover.chest.");
    }

    static boolean recommended(Plan.Step step, ItemStack stack) {
        return stack != null && stack.stackSize > 0 && step.recommends(stack, false);
    }

    static boolean chestSlot(String group) {
        // Standalone cover panels also contain the player's inventory.
        return "cover_chest_items".equals(group);
    }

    static final class Modern {
        static void visit(List<ModularPanel> panels, Plan.Step step, Consumer<Rectangle> mark) {
            for (int i = 0; i < panels.size(); i++) {
                ModularPanel panel = panels.get(i);
                if (isChest(panel.getName())) visit(panel, step, panels, i, mark);
            }
        }

        private static void visit(IWidget widget, Plan.Step step, List<ModularPanel> panels, int index,
                Consumer<Rectangle> mark) {
            if (!widget.isValid() || !widget.isEnabled()) return;
            if (widget instanceof ItemSlot) {
                ModularSlot slot = ((ItemSlot) widget).getSlot();
                if (slot == null || !chestSlot(slot.getSlotGroupName()) || !recommended(step, slot.getStack())) return;
                Area area = widget.getArea();
                // Panels are ordered front to back. Never paint through a dialog over this slot.
                for (int i = 0; i < index; i++) {
                    ModularPanel above = panels.get(i);
                    if (above.isValid() && above.isEnabled() && above.getArea().intersects(area)) return;
                }
                mark.accept(area);
                return;
            }
            for (IWidget child : widget.getChildren()) visit(child, step, panels, index, mark);
        }
    }

    static final class Legacy {
        // GT's MUI1 chest uses a package-private handler and has no named slot group.
        private static final String HANDLER = "gregtech.common.covers.CoverChest$LegacyLimitingItemStackHandler";

        static boolean supports(GuiContainer gui) {
            return gui instanceof ModularGui;
        }

        static void visit(GuiContainer gui, Plan.Step step, Consumer<Rectangle> mark) {
            ModularWindow window = ((ModularGui) gui).getContext().getCurrentWindow();
            if (window == null || !window.isEnabled()) return;
            for (Object entry : gui.inventorySlots.inventorySlots) {
                if (!(entry instanceof BaseSlot)) continue;
                BaseSlot slot = (BaseSlot) entry;
                if (!slot.isEnabled() || slot.isPhantom() || slot.getItemHandler() == null
                        || !HANDLER.equals(slot.getItemHandler().getClass().getName())
                        || !(slot.getParentWidget() instanceof SlotWidget)) continue;
                SlotWidget widget = (SlotWidget) slot.getParentWidget();
                if (widget.getWindow() == window && widget.isEnabled() && recommended(step, slot.getStack())) {
                    mark.accept(widget.getRenderAbsoluteRectangle());
                }
            }
        }
    }
}
