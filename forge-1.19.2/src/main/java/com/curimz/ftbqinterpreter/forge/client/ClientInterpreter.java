package com.curimz.ftbqinterpreter.forge.client;

import com.curimz.ftbqinterpreter.core.service.TranslationService;
import com.curimz.ftbqinterpreter.forge.FtbqInterpreter;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.ftb.mods.ftblibrary.util.ClientUtils;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.gui.quests.QuestScreen;
import dev.ftb.mods.ftbquests.util.TextUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/**
 * Client-side glue between FTB Quests and the core translation service. Only ever loaded on the physical client.
 */
public final class ClientInterpreter {

    private static final QuestRefresher REFRESHER = new QuestRefresher();
    private static final ShowOriginalKey SHOW_ORIGINAL = new ShowOriginalKey();
    private static volatile TranslationManager manager;
    private static volatile boolean hookSeen;
    /** Dev autotest switch that behaves like holding the "show original" key. */
    static volatile boolean forceOriginal;

    private ClientInterpreter() {
    }

    public static void init() {
        FtbqInterpreter.LOGGER.info("FTB Quests Interpreter initialising (client).");
        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, ClientConfig.SPEC, ClientConfig.FILE_NAME);

        manager = new TranslationManager(REFRESHER::requestRefresh, REFRESHER::requestRefresh);

        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
        modBus.addListener(ClientInterpreter::onClientSetup);
        modBus.addListener(ClientInterpreter::onRegisterKeys);
        modBus.addListener(ClientInterpreter::onRegisterReloadListeners);
        modBus.addListener(ClientInterpreter::onConfigLoading);
        modBus.addListener(ClientInterpreter::onConfigReloading);

        IEventBus forgeBus = MinecraftForge.EVENT_BUS;
        forgeBus.addListener(ClientInterpreter::onClientTick);
        forgeBus.addListener(ClientInterpreter::onScreenRender);
        forgeBus.addListener(ClientInterpreter::onRegisterCommands);
        forgeBus.addListener(ClientInterpreter::onGameShuttingDown);

        // Fallback in case the game exits without GameShuttingDownEvent (e.g. crash): flush the cache.
        Thread hook = new Thread(ClientInterpreter::shutdown, "FTBQI-Shutdown");
        try {
            Runtime.getRuntime().addShutdownHook(hook);
        } catch (IllegalStateException | SecurityException e) {
            // JVM already shutting down / not allowed
        }

        if (Boolean.getBoolean("ftbqi.autotest")) {
            DevAutotest.install(forgeBus);
        }
    }

    public static TranslationManager manager() {
        return manager;
    }

    static QuestRefresher refresher() {
        return REFRESHER;
    }

    // ------------------------------------------------------------------------------------------------- events

    private static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            updateLocale();
            manager.requestRebuild();
            // Dev-only check (set by the runClient config) that our mixin is applied to FTB Quests' TextUtils.
            if (Boolean.getBoolean("ftbqi.selftest")) {
                String out = TextUtils.parseRawText("&6ftbqi selftest").getString();
                FtbqInterpreter.LOGGER.info("[selftest] parseRawText hook seen={}, output='{}'", hookSeen, out);
            }
        });
    }

    private static void onRegisterKeys(RegisterKeyMappingsEvent event) {
        event.register(SHOW_ORIGINAL.mapping);
    }

    private static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        // Changing the game language triggers a resource reload; this runs after the LanguageManager's own listener.
        event.registerReloadListener((ResourceManagerReloadListener) resourceManager -> updateLocale());
    }

    private static void onConfigLoading(ModConfigEvent.Loading event) {
        if (event.getConfig().getSpec() == ClientConfig.SPEC) {
            manager.requestRebuild();
        }
    }

    private static void onConfigReloading(ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() == ClientConfig.SPEC) {
            FtbqInterpreter.LOGGER.info("FTB Quests Interpreter config changed; rebuilding the translation service.");
            manager.requestRebuild();
        }
    }

    private static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        try {
            if (SHOW_ORIGINAL.poll()) {
                REFRESHER.requestImmediateRefresh();
            }
            REFRESHER.tick();
        } catch (Throwable t) {
            FtbqInterpreter.LOGGER.debug("FTB Quests Interpreter tick failed", t);
        }
    }

    private static void onScreenRender(ScreenEvent.Render.Post event) {
        try {
            TranslationService s = manager.service();
            if (s == null || !ClientConfig.showTranslatingIndicator()
                    || ClientUtils.getGuiAs(event.getScreen(), QuestScreen.class) == null) {
                return;
            }
            int pending = s.pendingCount();
            if (pending <= 0 || isShowingOriginal()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            Font font = mc.font;
            Component text = Component.translatable("ftbquests_interpreter.indicator.translating", pending);
            PoseStack pose = event.getPoseStack();
            pose.pushPose();
            pose.translate(0, 0, 500);
            int x = (event.getScreen().width - font.width(text)) / 2;
            int y = event.getScreen().height - font.lineHeight - 3;
            font.drawShadow(pose, text, x, y, 0xA0D0D0D0);
            pose.popPose();
        } catch (Throwable t) {
            // never break rendering
        }
    }

    private static void onRegisterCommands(RegisterClientCommandsEvent event) {
        ClientCommands.register(event.getDispatcher(), manager, REFRESHER);
    }

    private static void onGameShuttingDown(GameShuttingDownEvent event) {
        shutdown();
    }

    private static void shutdown() {
        TranslationManager m = manager;
        if (m != null) {
            m.shutdown();
        }
    }

    /** Reads the selected game language and hands it to the service (switch happens off-thread). */
    static void updateLocale() {
        try {
            Minecraft mc = Minecraft.getInstance();
            String code = mc.getLanguageManager().getSelected().getCode();
            manager.setGameLocale(code);
        } catch (Throwable t) {
            FtbqInterpreter.LOGGER.warn("Could not read the selected game language", t);
        }
    }

    private static boolean isShowingOriginal() {
        return forceOriginal || SHOW_ORIGINAL.isHeld();
    }

    // -------------------------------------------------------------------------------------------- mixin entry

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
            TranslationManager m = manager;
            TranslationService s = m == null ? null : m.service();
            if (s == null || isShowingOriginal()) {
                return raw;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || !mc.isSameThread()) {
                return raw; // e.g. integrated server thread: leave server-side copies untouched
            }
            if (!ClientQuestFile.exists() || ClientQuestFile.INSTANCE.canEdit()) {
                return raw; // editing mode always shows the original text
            }
            String out = s.translateOrQueue(raw);
            return out == null ? raw : out;
        } catch (Throwable t) {
            FtbqInterpreter.LOGGER.debug("Translation hook failed; showing original text", t);
            return raw;
        }
    }
}
