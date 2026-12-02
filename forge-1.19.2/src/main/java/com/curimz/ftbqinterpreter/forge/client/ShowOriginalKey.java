package com.curimz.ftbqinterpreter.forge.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.settings.KeyConflictContext;
import org.lwjgl.glfw.GLFW;

/**
 * "Hold to show original text" key. Unbound by default (players can bind it under Controls; Left Alt is a good
 * choice). The quest book is a screen, and vanilla does not update {@link KeyMapping#isDown()} while a screen is
 * open, so the physical key state is polled every client tick instead.
 */
public final class ShowOriginalKey {

    public static final String CATEGORY = "key.categories.ftbquests_interpreter";

    public final KeyMapping mapping = new KeyMapping("key.ftbquests_interpreter.show_original",
            KeyConflictContext.UNIVERSAL, InputConstants.UNKNOWN, CATEGORY);

    private volatile boolean held;

    public boolean isHeld() {
        return held;
    }

    /** Polls the key. @return true if the held state changed */
    public boolean poll() {
        boolean now = isPhysicallyDown();
        if (now != held) {
            held = now;
            return true;
        }
        return false;
    }

    private boolean isPhysicallyDown() {
        Minecraft mc = Minecraft.getInstance();
        if (mapping.isUnbound() || mc.getWindow() == null) {
            return false;
        }
        InputConstants.Key key = mapping.getKey();
        long window = mc.getWindow().getWindow();
        if (key.getType() == InputConstants.Type.KEYSYM) {
            return InputConstants.isKeyDown(window, key.getValue());
        }
        if (key.getType() == InputConstants.Type.MOUSE) {
            return GLFW.glfwGetMouseButton(window, key.getValue()) == GLFW.GLFW_PRESS;
        }
        return mapping.isDown();
    }
}
