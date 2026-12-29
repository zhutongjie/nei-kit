package cr.chromapie.neikit;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.resources.I18n;

import org.lwjgl.opengl.GL11;

import codechicken.nei.guihook.GuiContainerManager;
import codechicken.nei.util.ReadableNumberConverter;

final class HudOverlay {
    private static final int PAD = 5;
    static final int PANEL = 0xEB101B26;
    static final int BAND = 0xF01D3245;
    static final int TEXT = 0xF1F7FE;
    static final int MUTED = 0xBDD0E3;
    static final int ACCENT = 0x75DAF5;
    static final int PARTIAL = 0x54DAFF;
    static final int READY = 0x78F4AB;
    private static final int GATHER = 0xFF8D91;
    private static final int STAGED = 0xDDA6FF;
    private static final int WAITING = 0xFFCA69;
    private static final int WORKBENCH = 0x8FC5FF;
    private static final int ICON_COLUMN = OverlayItems.SIZE + 4;

    private static final List<RowText> labels = new ArrayList<>();
    private static Plan displayed;
    private static String heading;
    private static String batch;
    private static String blocked;
    private static String more;
    private static int hidden;

    private HudOverlay() {}

    static void invalidate() {
        displayed = null;
        labels.clear();
    }

    static String rounds(long ready, long total) {
        return "×" + (ready > 0 && ready < total ? ready + "/" : "") + total;
    }

    static boolean wrapMachine(int textWidth, int statusWidth, int machineWidth, int icons) {
        if (machineWidth == 0 && icons == 0) return false;
        return statusWidth + machineWidth + icons * OverlayItems.PITCH > textWidth;
    }

    // Measure and draw from the same row. Reuse the strings until the plan or viewport changes.
    private static final class RowText {
        final String name;
        final String quantity;
        final String status;
        final String shortage;
        final List<String> tools = new ArrayList<>();
        final String machine;
        final int color;
        final int amountWidth;
        final int statusWidth;
        final int icons;
        final int detailHeight;
        final boolean wrap;
        final int height;

        RowText(FontRenderer font, int width, Plan.Step step, boolean first) {
            int textWidth = Math.max(0, width - ICON_COLUMN);
            Plan.Product item = step.items.get(0);
            boolean gather = step.status == Plan.Status.GATHER;
            color = stepColor(step);
            String amount = gather ? item.amount + (item.fluid ? " L" : "") : rounds(step.carriedCrafts, step.crafts);
            if (font.getStringWidth(amount) > textWidth / 2) {
                String total = ReadableNumberConverter.INSTANCE.toWideReadableForm(gather ? item.amount : step.crafts);
                amount = gather ? total + (item.fluid ? " L" : "") : "×" + (step.partial()
                        ? ReadableNumberConverter.INSTANCE.toWideReadableForm(step.carriedCrafts) + "/" : "") + total;
            }
            quantity = fit(font, amount, textWidth - 15);
            amountWidth = font.getStringWidth(quantity);
            name = fit(font, step.items.size() == 1 ? item.name : item.name + " +" + (step.items.size() - 1),
                    textWidth - amountWidth - 3);
            status = Settings.statusLabels ? fit(font, I18n.format("neikit.hud.status." + statusKey(step)), textWidth - 4) : "";
            statusWidth = status.isEmpty() ? 0 : font.getStringWidth(status) + 4;
            int reserved = statusWidth == 0 ? 0 : statusWidth + 4;
            String handler = !gather && (first || Settings.statusLabels || !step.inputIcons().isEmpty())
                    ? step.machineLabel() : "";
            int length = font.getStringWidth(handler);
            if (first && Settings.showReusableItems) {
                for (net.minecraft.item.ItemStack tool : step.reusable) {
                    tools.add(fit(font, I18n.format("neikit.setup.short", tool.getDisplayName()), width - ICON_COLUMN));
                }
            }
            int count = first ? step.circuits.size() : step.inputIcons().size();
            wrap = first && wrapMachine(textWidth, reserved, length, count);
            int available = Math.max(0, wrap ? width : textWidth - reserved);
            // Leave space for the setting and a recognizable machine name even with a long translation.
            int minTitle = Math.min(length, first ? 40 : 28);
            icons = Math.min(count, Math.max(0, available - minTitle) / OverlayItems.PITCH);
            machine = fit(font, handler, available - icons * OverlayItems.PITCH);
            int line = font.FONT_HEIGHT;
            int details = machine.isEmpty() && icons == 0 ? 0 : icons == 0 ? line : Math.max(line, OverlayItems.SIZE);
            int tag = status.isEmpty() ? 0 : line + 2;
            detailHeight = wrap ? details : Math.max(tag, details);
            int lines = line;
            if (wrap) lines = Math.max(OverlayItems.SIZE, lines + (tag > 0 ? 2 + tag : 0));
            if (detailHeight > 0) lines += 2 + detailHeight;
            shortage = first && Settings.nextInput && step.carriedCrafts == 0 && step.missingInput != null
                    ? fit(font, I18n.format("neikit.hud.shortage", step.missingAmount, step.missingInput.getDisplayName()), width)
                    : null;
            height = 6 + Math.max(OverlayItems.SIZE, lines) + tools.size() * Math.max(OverlayItems.PITCH, line + 2)
                    + (shortage == null ? 0 : line + 3);
        }
    }

    private static int cachedWidth;
    private static int cachedFont;

    private static void prepareText(Plan plan, FontRenderer font, int width, int limit) {
        if (displayed != plan || cachedWidth != width || cachedFont != font.FONT_HEIGHT) {
            displayed = plan;
            cachedWidth = width;
            cachedFont = font.FONT_HEIGHT;
            labels.clear();
            batch = plan.focusedBatch.size() > 1 ? I18n.format("neikit.hud.batch", plan.focusedBatch.size()) : "";
            if (font.getStringWidth(batch) > width / 2) batch = "+" + (plan.focusedBatch.size() - 1);
            heading = fit(font, I18n.format("neikit.hud.title"), width - (batch.isEmpty() ? 0 : font.getStringWidth(batch) + 4));
            blocked = plan.blocked.isEmpty() ? "" : fit(font, I18n.format("neikit.hud.blocked", plan.blocked.size()), width);
            hidden = 0;
        }
        while (labels.size() < limit) {
            labels.add(new RowText(font, width, plan.displaySteps.get(labels.size()), labels.isEmpty()));
        }
    }

    static Rectangle draw(FontRenderer font, ScaledResolution resolution, Plan plan) {
        int width = Math.min(Settings.maxWidth, resolution.getScaledWidth());
        int screenHeight = resolution.getScaledHeight();
        int line = font.FONT_HEIGHT + 4;
        int header = font.FONT_HEIGHT + 2 * PAD;
        int footer = plan.blocked.isEmpty() ? 0 : line;
        int content = width - 2 * PAD;
        int total = plan.displaySteps.size();
        int limit = Math.min(total, Settings.maxRows);
        prepareText(plan, font, content, limit);
        int height = header + footer;
        int rows = 0;
        while (rows < limit) {
            int next = height + labels.get(rows).height;
            if (next + (rows + 1 < total ? line : 0) > screenHeight) break;
            height = next;
            rows++;
        }
        if (rows < total && height + line <= screenHeight) {
            height += line;
            if (hidden != total - rows) {
                hidden = total - rows;
                more = fit(font, I18n.format("neikit.hud.more", hidden), content);
            }
        } else hidden = 0;
        int xInset = Math.min(Settings.offsetX, resolution.getScaledWidth() - width);
        int yInset = Math.min(Settings.offsetY, Math.max(0, screenHeight - height));
        int x = Settings.corner.right() ? resolution.getScaledWidth() - width - xInset : xInset;
        int y = Settings.corner.bottom() ? screenHeight - height - yInset : yInset;
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        try {
            if (rows > 0) OverlayItems.prepare();
            GuiContainerManager.enable2DRender();
            Gui.drawRect(x, y, x + width, y + height, PANEL);
            Gui.drawRect(x, y, x + width, y + header, BAND);
            int accent = plan.focusedStep() == null || plan.focusedStep().recipeColor == 0
                    ? ACCENT : plan.focusedStep().recipeColor;
            Gui.drawRect(x, y, x + width, y + 1, 0xFF000000 | accent);
            font.drawStringWithShadow(heading, x + PAD, y + PAD, TEXT);
            if (!batch.isEmpty()) font.drawStringWithShadow(batch, x + width - PAD - font.getStringWidth(batch), y + PAD, ACCENT);
            int top = y + header;
            for (int i = 0; i < rows; i++) {
                Plan.Step step = plan.displaySteps.get(i);
                RowText row = labels.get(i);
                if (i == 0 && step == plan.focusedStep()) {
                    Gui.drawRect(x, top, x + width, top + row.height, 0x12000000 | row.color);
                } else if (i > 0) {
                    Gui.drawRect(x + PAD, top, x + width - PAD, top + 1, 0x263D6687);
                }
                drawStep(font, step, row, x, top, width);
                top += row.height;
            }
            if (hidden > 0) {
                font.drawStringWithShadow(more, x + PAD, top + 2, MUTED);
                top += line;
            }
            if (!blocked.isEmpty()) font.drawStringWithShadow(blocked, x + PAD, top + 2, WAITING);
        } finally {
            GL11.glPopAttrib();
        }
        return new Rectangle(x, y, width, height);
    }

    private static void drawStep(FontRenderer font, Plan.Step step, RowText row, int x, int y, int width) {
        int left = x + PAD + ICON_COLUMN;
        int right = x + width - PAD;
        int top = y + 3;
        if (!row.status.isEmpty()) Gui.drawRect(x, top, x + 2, y + row.height - 3, 0xFF000000 | row.color);
        OverlayItems.draw(x + PAD, top, step.items.get(0).icon, true, "");
        font.drawStringWithShadow(row.name, left, top, Settings.statusLabels ? TEXT : row.color);
        font.drawStringWithShadow(row.quantity, right - row.amountWidth, top, row.color);
        top += font.FONT_HEIGHT + 2;
        if (!row.status.isEmpty()) {
            int badge = row.wrap ? top : top + (row.detailHeight - font.FONT_HEIGHT - 2) / 2;
            Gui.drawRect(left, badge, left + row.statusWidth, badge + font.FONT_HEIGHT + 2, 0x22000000 | row.color);
            font.drawStringWithShadow(row.status, left + 2, badge + 1, row.color);
            left += row.statusWidth + 4;
        }
        if (row.wrap) {
            left = x + PAD;
            top = y + 5 + Math.max(OverlayItems.SIZE, font.FONT_HEIGHT + (row.status.isEmpty() ? 0 : font.FONT_HEIGHT + 4));
        }
        if (!row.machine.isEmpty()) {
            font.drawStringWithShadow(row.machine, left, top + (row.detailHeight - font.FONT_HEIGHT) / 2, MUTED);
        }
        OverlayItems.drawInputs(step, row.icons, right - row.icons * OverlayItems.PITCH, top + (row.detailHeight - OverlayItems.SIZE) / 2);
        if (!row.tools.isEmpty()) {
            int line = Math.max(OverlayItems.PITCH, font.FONT_HEIGHT + 2);
            int bottom = y + row.height - 3 - (row.shortage == null ? 0 : font.FONT_HEIGHT + 3);
            for (int i = 0; i < row.tools.size(); i++) {
                int at = bottom - (row.tools.size() - i) * line;
                OverlayItems.draw(x + PAD, at + 1, step.reusable.get(i), false, "");
                font.drawStringWithShadow(row.tools.get(i), x + PAD + ICON_COLUMN, at + (line - font.FONT_HEIGHT) / 2, ACCENT);
            }
        }
        if (row.shortage != null) {
            font.drawStringWithShadow(row.shortage, x + PAD, y + row.height - font.FONT_HEIGHT - 3, WAITING);
        }
    }

    static String statusKey(Plan.Step step) {
        if (step.partial()) return "partial";
        if (step.carriedCrafts > 0) return "ready";
        if (step.status == Plan.Status.GATHER) return "gather";
        return step.status == Plan.Status.STAGED ? "staged" : "missing";
    }

    private static int stepColor(Plan.Step step) {
        if (step.partial()) return PARTIAL;
        if (step.carriedCrafts > 0) return READY;
        return step.status == Plan.Status.READY ? WAITING : color(step.status);
    }

    static int color(Plan.Step step, boolean workbenchReady) {
        if (step.partial()) return PARTIAL;
        if (workbenchReady && step.status == Plan.Status.READY) return WORKBENCH;
        return color(step.status);
    }

    static int color(Plan.Status status) {
        switch (status) {
            case GATHER: return GATHER;
            case READY: return READY;
            case STAGED: return STAGED;
            default: return WAITING;
        }
    }

    static void text(FontRenderer font, String value, int x, int y, int width, int color) {
        if (width > 0) font.drawStringWithShadow(fit(font, value, width), x, y, color);
    }

    static String fit(FontRenderer font, String value, int width) {
        if (width <= 0) return "";
        if (font.getStringWidth(value) <= width) return value;
        int textWidth = width - font.getStringWidth("…");
        return textWidth >= 0 ? font.trimStringToWidth(value, textWidth) + "…" : "";
    }
}
