package com.curimz.ftbqinterpreter.forge.client;

import com.curimz.ftbqinterpreter.core.service.NoopTranslator;
import com.curimz.ftbqinterpreter.core.service.Translator;
import com.curimz.ftbqinterpreter.forge.FtbqInterpreter;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.util.TextUtils;
import net.minecraft.client.Minecraft;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/**
 * Client-side glue between FTB Quests and the core {@link Translator}. Only ever loaded on the physical client.
 * WP3 replaces the {@link NoopTranslator} with the real service and adds locale tracking, refresh and config.
 */
public final class ClientInterpreter {

    private static volatile Translator translator = new NoopTranslator();
    private static volatile boolean hookSeen;

    private ClientInterpreter() {
    }

    public static void init() {
        FtbqInterpreter.LOGGER.info("FTB Quests Interpreter initialising (client).");
        FMLJavaModLoadingContext.get().getModEventBus().addListener(ClientInterpreter::onClientSetup);
    }

    private static void onClientSetup(FMLClientSetupEvent event) {
        // Dev-only check (set by the runClient config) that our mixin is applied to FTB Quests' TextUtils.
        if (Boolean.getBoolean("ftbqi.selftest")) {
            event.enqueueWork(() -> {
                String out = TextUtils.parseRawText("&6ftbqi selftest").getString();
                FtbqInterpreter.LOGGER.info("[selftest] parseRawText hook seen={}, output='{}'", hookSeen, out);
            });
        }
    }

    /**
     * Called from the {@code TextUtils.parseRawText} mixin for every quest string about to be displayed.
     * Must never throw and never block; returns {@code raw} unchanged whenever translation does not apply.
     */
    public static String translateForDisplay(String raw) {
        if (!hookSeen) {
            hookSeen = true;
            FtbqInterpreter.LOGGER.info("FTB Quests text hook is active.");
        }
        if (raw == null || raw.isBlank()) {
            return raw;
        }
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || !mc.isSameThread()) {
                return raw; // e.g. integrated server thread: leave server-side copies untouched
            }
            if (!ClientQuestFile.exists() || ClientQuestFile.INSTANCE.canEdit()) {
                return raw; // editing mode always shows the original text
            }
            return translator.translateOrQueue(raw);
        } catch (Throwable t) {
            FtbqInterpreter.LOGGER.debug("Translation hook failed; showing original text", t);
            return raw;
        }
    }
}
