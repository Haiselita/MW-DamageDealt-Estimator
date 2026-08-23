package com.example.examplemod;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.ScaledResolution;
import org.lwjgl.input.Keyboard;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Drag the damage overlay wherever you want it.
 *
 * The world keeps rendering behind this screen and no dark background is drawn,
 * so what you are dragging is the overlay against the scene it will sit on. The
 * position is stored as a fraction of the screen, so text on the right half is
 * right-aligned automatically and the block survives a resolution change.
 */
public class GuiOverlayPosition extends GuiScreen {

    private static final int BUTTON_DONE = 0;
    private static final int BUTTON_RESET = 1;

    /** Height of the button strip at the bottom, kept clear of dragging. */
    private static final int BUTTON_ZONE = 44;

    private static final List<String> SAMPLE = Arrays.asList(
            "§cRed §f(1482.5)",
            "§9Blue §f(1130.0)",
            "§eYellow §f(864.5)",
            "§aGreen §f(512.0)"
    );

    private final AttackDamageEstimatorMod mod;

    private boolean dragging = false;
    private int grabX = 0;
    private int grabY = 0;

    public GuiOverlayPosition(AttackDamageEstimatorMod mod) {
        this.mod = mod;
    }

    @Override
    public void initGui() {
        buttonList.clear();
        buttonList.add(new GuiButton(BUTTON_DONE, width / 2 - 102, height - 28, 100, 20, "Done"));
        buttonList.add(new GuiButton(BUTTON_RESET, width / 2 + 2, height - 28, 100, 20, "Reset"));
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    @Override
    public void onGuiClosed() {
        mod.saveConfig();
    }

    /** The real overlay when there is one, a stand-in when the stats are empty. */
    private List<String> previewLines() {
        List<String> lines = mod.buildOverlayLines();
        return lines.isEmpty() ? new ArrayList<String>(SAMPLE) : lines;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        ScaledResolution sr = new ScaledResolution(mc);
        List<String> lines = previewLines();
        int[] box = mod.overlayBounds(sr, lines);

        // A frame with a bit of padding, so the grab area is obvious and small
        // blocks are still easy to hit.
        int pad = 2;
        drawRect(box[0] - pad, box[1] - pad,
                box[0] + box[2] + pad, box[1] + box[3] + pad,
                dragging ? 0x60FFFFFF : 0x40000000);

        mod.drawOverlayLines(lines, box[0], box[1], box[2], mod.isRightAligned(sr, box));

        String hint = "Drag the box. Arrow keys nudge by one pixel.";
        drawCenteredString(fontRendererObj, hint, width / 2, height - 44, 0xC0C0C0);

        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int button) throws java.io.IOException {
        super.mouseClicked(mouseX, mouseY, button);
        if (button != 0 || mouseY > height - BUTTON_ZONE) return;

        ScaledResolution sr = new ScaledResolution(mc);
        int[] box = mod.overlayBounds(sr, previewLines());

        if (mouseX >= box[0] - 2 && mouseX <= box[0] + box[2] + 2
                && mouseY >= box[1] - 2 && mouseY <= box[1] + box[3] + 2) {
            dragging = true;
            grabX = mouseX - box[0];
            grabY = mouseY - box[1];
        }
    }

    @Override
    protected void mouseClickMove(int mouseX, int mouseY, int button, long timeSinceClick) {
        if (!dragging) return;
        mod.setOverlayPos((mouseX - grabX) / (float) width, (mouseY - grabY) / (float) height);
    }

    @Override
    protected void mouseReleased(int mouseX, int mouseY, int button) {
        dragging = false;
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) throws java.io.IOException {
        int dx = 0;
        int dy = 0;
        switch (keyCode) {
            case Keyboard.KEY_LEFT:  dx = -1; break;
            case Keyboard.KEY_RIGHT: dx = 1;  break;
            case Keyboard.KEY_UP:    dy = -1; break;
            case Keyboard.KEY_DOWN:  dy = 1;  break;
            default:
                super.keyTyped(typedChar, keyCode);
                return;
        }

        ScaledResolution sr = new ScaledResolution(mc);
        int[] box = mod.overlayBounds(sr, previewLines());
        mod.setOverlayPos((box[0] + dx) / (float) width, (box[1] + dy) / (float) height);
    }

    @Override
    protected void actionPerformed(GuiButton button) throws java.io.IOException {
        if (button.id == BUTTON_RESET) {
            mod.resetOverlayPos();
        } else if (button.id == BUTTON_DONE) {
            mc.displayGuiScreen(null);
        }
    }
}
