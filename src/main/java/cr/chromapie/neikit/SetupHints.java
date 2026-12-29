package cr.chromapie.neikit;

import java.awt.Rectangle;
import java.util.List;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.resources.I18n;
import net.minecraft.item.ItemStack;

import org.lwjgl.opengl.GL11;

import com.cleanroommc.modularui.api.IMuiScreen;
import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.widget.sizer.Area;
import com.cleanroommc.modularui.widgets.layout.Grid;
import com.cleanroommc.modularui.widgets.slot.ItemSlot;

import codechicken.nei.guihook.GuiContainerManager;
import gregtech.common.modularui2.widget.GhostCircuitSlotWidget;
import gregtech.common.modularui2.widget.GhostMoldSlotWidget;
import gregtech.common.modularui2.widget.SlotLikeButtonWidget;

/** Read-only settings for GT machines, input buses and their selection dialogs. */
final class SetupHints {
    private static final int CIRCUIT = 0xFFDF69;
    private static final int TOOL = 0x83ECE4;

    private SetupHints() {}

    static void draw(GuiContainer gui, Plan.Step step, boolean matched, boolean bus) {
        boolean circuit = Settings.circuitHints && !step.circuits.isEmpty();
        boolean tool = Settings.showReusableItems && !step.reusable.isEmpty();
        if (!circuit && !tool) return;
        ModularScreen screen = ((IMuiScreen) gui).getScreen();
        if (screen == null) return;
        if (tool) CoverHints.Modern.visit(screen.getPanelManager().getOpenPanels(), step, SetupHints::markReusable);
        ModularPanel panel = screen.getPanelManager().getTopMostPanel();
        if (panel == null || !panel.isValid()) return;
        String name = panel.getName();
        if (CoverHints.isChest(name)) return;
        boolean programmer = "circuit_programmer".equals(name);
        boolean circuits = programmer || "programmed_circuit".equals(name) || "circuit_selector".equals(name);
        boolean molds = "mold_selector".equals(name);
        if (circuits) tool = false;
        else if (molds) circuit = false;
        else if (panel != screen.getMainPanel() || !matched && !bus) return;
        if (!circuit && !tool) return;

        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        try {
            GuiContainerManager.enable2DRender();
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            highlight(panel, step, circuit, tool, circuits || molds, programmer);
            drawLabel(gui, screen.getMainPanel().getArea(), panel.getArea(), step, circuit, tool);
        } finally {
            GL11.glPopAttrib();
        }
    }

    static int slotColor(IWidget widget, Plan.Step step, boolean circuit, boolean tool, boolean selector) {
        if (selector) {
            // The separate "current" readout also uses a slot-like button. Only mark choices.
            if (!(widget instanceof SlotLikeButtonWidget) || !(widget.getParent() instanceof Grid)) return 0;
            ItemStack choice = ((SlotLikeButtonWidget) widget).getStackForRecipeViewer();
            return step.recommends(choice, circuit) ? (circuit ? CIRCUIT : TOOL) : 0;
        }
        boolean isCircuit = widget instanceof GhostCircuitSlotWidget;
        if (isCircuit && !circuit) return 0;
        if (!isCircuit && (!tool || !(widget instanceof GhostMoldSlotWidget))) return 0;
        // GT synchronizes a ghost item even when its stack size is zero. Match its actual
        // type and setting on every draw so scrolling or clearing the slot updates immediately.
        ItemSlot slot = (ItemSlot) widget;
        if (slot.getSyncHandler() == null || !step.recommends(slot.getStackForRecipeViewer(), isCircuit)) return 0;
        return isCircuit ? CIRCUIT : TOOL;
    }

    private static void highlight(IWidget widget, Plan.Step step, boolean circuit, boolean tool,
            boolean selector, boolean programmer) {
        if (!widget.isValid() || !widget.isEnabled()) return;
        int color = slotColor(widget, step, circuit, tool, selector);
        if (color != 0) outline(widget.getArea(), color);
        List<IWidget> children = widget.getChildren();
        if (programmer && widget instanceof Grid && children.size() == 24) {
            for (ItemStack setting : step.circuits) {
                int number = setting.getItemDamage();
                if (number >= 1 && number <= children.size()) outline(children.get(number - 1).getArea(), CIRCUIT);
            }
            return;
        }
        for (IWidget child : children) highlight(child, step, circuit, tool, selector, programmer);
    }

    static void markReusable(Rectangle cell) {
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_COLOR_BUFFER_BIT);
        try {
            GuiContainerManager.enable2DRender();
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            Gui.drawRect(cell.x, cell.y, cell.x + cell.width, cell.y + cell.height, 0x48000000 | TOOL);
            outline(cell, TOOL);
        } finally {
            GL11.glPopAttrib();
        }
    }

    private static void outline(Rectangle cell, int color) {
        int x = cell.x, y = cell.y, r = x + cell.width, b = y + cell.height;
        int tint = 0xFF000000 | color;
        Gui.drawRect(x, y, r, y + 1, tint);
        Gui.drawRect(x, b - 1, r, b, tint);
        Gui.drawRect(x, y, x + 1, b, tint);
        Gui.drawRect(r - 1, y, r, b, tint);
    }

    private static void drawLabel(GuiContainer gui, Area main, Area panel, Plan.Step step, boolean circuit, boolean tool) {
        FontRenderer font = gui.mc.fontRenderer;
        int rows = (circuit ? 1 : 0) + (tool ? step.reusable.size() : 0);
        int line = Math.max(18, font.FONT_HEIGHT + 4);
        int width = Math.min(gui.width - 4, Math.max(170, main.width));
        int height = line * rows + 4;
        int x = Math.max(2, Math.min(gui.width - width - 2, main.mx() - width / 2));
        int y = InputHints.setupLabelY(main, panel, height, gui.height);
        if (y < 0 || width <= 26) return;
        Gui.drawRect(x, y, x + width, y + height, HudOverlay.PANEL);
        y += 2;
        if (circuit) {
            row(font, step.circuits.get(0), I18n.format("neikit.circuit.recommended", step.circuitSuffix),
                    x, y, width, line, CIRCUIT);
            y += line;
        }
        if (tool) {
            for (ItemStack stack : step.reusable) {
                row(font, stack, I18n.format("neikit.setup.reusable", stack.getDisplayName()),
                        x, y, width, line, TOOL);
                y += line;
            }
        }
    }

    private static void row(FontRenderer font, ItemStack icon, String label, int x, int y, int width, int line, int color) {
        Gui.drawRect(x, y, x + 2, y + line, 0xFF000000 | color);
        OverlayItems.draw(x + 5, y + (line - 16) / 2, icon, false, "");
        HudOverlay.text(font, label, x + 24, y + (line - font.FONT_HEIGHT) / 2, width - 28, color);
    }
}
