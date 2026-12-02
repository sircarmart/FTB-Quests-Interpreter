package com.curimz.ftbqinterpreter.forge.client;

import com.curimz.ftbqinterpreter.core.service.TranslationService;
import com.curimz.ftbqinterpreter.forge.FtbqInterpreter;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.quest.Chapter;
import dev.ftb.mods.ftbquests.quest.Quest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.resources.language.LanguageInfo;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;

/**
 * Development-only end-to-end check. Inert unless the JVM property {@code ftbqi.autotest=true} is set, which only
 * happens in the Gradle {@code runClient} config when the build is run with {@code -PftbqiAutotest}.
 *
 * <p>Loads the first singleplayer world in {@code run/saves} (or creates one), opens the quest book on the first quest with a
 * description, waits for translations, and saves screenshots to {@code run/screenshots/ftbqi-autotest-*.png}:
 * translated, "show original", edit mode, after edit mode, and after a live language switch. Then switches back
 * to the starting language and (with {@code ftbqi.autotest.quit=true}) quits the game.
 */
final class DevAutotest {

    private static final String SECOND_LOCALE = System.getProperty("ftbqi.autotest.locale2", "fr_fr");
    private static final long SETTLE_MS = 2500;
    private static final long TRANSLATE_TIMEOUT_MS = 120_000;

    private int step;
    private long stepStart = System.currentTimeMillis();
    private long settledSince;
    private boolean actionDone;
    private String startLocale;
    private Quest quest;
    private Quest imageQuest;
    private boolean indicatorShot;

    private DevAutotest() {
    }

    static void install(IEventBus forgeBus) {
        FtbqInterpreter.LOGGER.info("[autotest] enabled");
        DevAutotest t = new DevAutotest();
        forgeBus.addListener((TickEvent.ClientTickEvent e) -> {
            if (e.phase == TickEvent.Phase.END) {
                try {
                    t.tick();
                } catch (Throwable ex) {
                    FtbqInterpreter.LOGGER.error("[autotest] failed at step {}", t.step, ex);
                    t.step = 99;
                }
            }
        });
    }

    private void next() {
        goTo(step + 1);
    }

    private void goTo(int nextStep) {
        step = nextStep;
        stepStart = System.currentTimeMillis();
        settledSince = 0;
        actionDone = false;
        FtbqInterpreter.LOGGER.info("[autotest] step {}", step);
    }

    private long elapsed() {
        return System.currentTimeMillis() - stepStart;
    }

    private void tick() {
        Minecraft mc = Minecraft.getInstance();
        switch (step) {
            case 0 -> {
                if (mc.screen instanceof TitleScreen && mc.getOverlay() == null && elapsed() > 2000) {
                    String world = findWorld(mc);
                    if (world != null) {
                        FtbqInterpreter.LOGGER.info("[autotest] loading world '{}'", world);
                        mc.createWorldOpenFlows().loadLevel(mc.screen, world);
                    } else {
                        FtbqInterpreter.LOGGER.info("[autotest] creating world");
                        CreateWorldScreen.openFresh(mc, mc.screen);
                    }
                    next();
                }
            }
            case 1 -> {
                if (mc.screen instanceof CreateWorldScreen screen && !actionDone && elapsed() > 1000) {
                    Button create = findButton(screen, "selectWorld.create");
                    if (create != null) {
                        create.onPress();
                        actionDone = true;
                    }
                }
                if (mc.player != null && mc.level != null) {
                    next();
                }
            }
            case 2 -> {
                if (mc.player != null && ClientQuestFile.exists() && !ClientQuestFile.INSTANCE.self.isLocked()
                        && elapsed() > 5000) {
                    startLocale = mc.getLanguageManager().getSelected().getCode();
                    quest = pickQuest();
                    FtbqInterpreter.LOGGER.info("[autotest] locale={}, quest={}", startLocale,
                            quest == null ? null : quest.getCodeString());
                    openBook();
                    next();
                }
            }
            case 3 -> {
                TranslationService svc = ClientInterpreter.manager().service();
                if (!indicatorShot && elapsed() > 1500 && svc != null && svc.pendingCount() > 0) {
                    indicatorShot = true;
                    shot("0-indicator");
                }
                if (settled(TRANSLATE_TIMEOUT_MS)) {
                    shot("1-" + startLocale + "-translated");
                    imageQuest = pickImageQuest();
                    if (imageQuest != null) {
                        FtbqInterpreter.LOGGER.info("[autotest] image quest={}", imageQuest.getCodeString());
                        ClientQuestFile.openGui(imageQuest, true);
                    }
                    goTo(30);
                }
            }
            case 30 -> {
                if (elapsed() > 1000 && settled(TRANSLATE_TIMEOUT_MS)) {
                    shot("1b-image-quest");
                    logTitles();
                    goTo(31);
                }
            }
            case 31 -> {
                if (elapsed() > 1000 && settled(TRANSLATE_TIMEOUT_MS)) {
                    logTitles(); // second pass: titles queued by the first pass are translated now
                    openBook();
                    goTo(32);
                }
            }
            case 32 -> {
                if (elapsed() > 1000 && settled(TRANSLATE_TIMEOUT_MS)) {
                    ClientInterpreter.forceOriginal = true;
                    ClientInterpreter.refresher().requestImmediateRefresh();
                    goTo(4);
                }
            }
            case 4 -> {
                if (elapsed() > 1500) {
                    shot("2-show-original");
                    ClientInterpreter.forceOriginal = false;
                    ClientInterpreter.refresher().requestImmediateRefresh();
                    runServerCommand("ftbquests editing_mode true");
                    next();
                }
            }
            case 5 -> {
                if (elapsed() > 3000) {
                    if (!actionDone) {
                        openBook(); // FTB closes the quest view when edit mode toggles
                        actionDone = true;
                    }
                    if (elapsed() > 5500) {
                        shot("3-edit-mode");
                        runServerCommand("ftbquests editing_mode false");
                        next();
                    }
                }
            }
            case 6 -> {
                if (elapsed() > 3000 && !actionDone) {
                    openBook();
                    actionDone = true;
                }
                if (actionDone && elapsed() > 6000 && settled(TRANSLATE_TIMEOUT_MS)) {
                    shot("4-after-edit-mode");
                    setLanguage(SECOND_LOCALE);
                    next();
                }
            }
            case 7 -> {
                if (mc.getOverlay() == null && elapsed() > 3000 && settled(TRANSLATE_TIMEOUT_MS)) {
                    shot("5-" + SECOND_LOCALE);
                    setLanguage(startLocale);
                    next();
                }
            }
            case 8 -> {
                if (mc.getOverlay() == null && elapsed() > 3000 && settled(TRANSLATE_TIMEOUT_MS)) {
                    shot("6-" + startLocale + "-again");
                    clientCommand("ftbqi status");
                    clientCommand("ftbqi cache clear");
                    next();
                }
            }
            case 9 -> {
                if (elapsed() > 2000 && !actionDone) {
                    clientCommand("ftbqi reload");
                    actionDone = true;
                }
                if (actionDone && elapsed() > 5000 && settled(TRANSLATE_TIMEOUT_MS)) {
                    clientCommand("ftbqi status");
                    shot("7-after-cache-clear-and-reload");
                    FtbqInterpreter.LOGGER.info("[autotest] done");
                    next();
                }
            }
            case 10 -> {
                if (elapsed() > 1000 && Boolean.getBoolean("ftbqi.autotest.quit")) {
                    FtbqInterpreter.LOGGER.info("[autotest] quitting");
                    step = 99;
                    mc.stop();
                }
            }
            default -> {
            }
        }
    }

    /** True once nothing is pending and no refresh is due for {@value #SETTLE_MS} ms, or on timeout. */
    private boolean settled(long timeout) {
        TranslationService s = ClientInterpreter.manager().service();
        boolean idle = s != null && s.pendingCount() == 0 && ClientInterpreter.refresher().isIdle();
        long now = System.currentTimeMillis();
        if (!idle) {
            settledSince = 0;
        } else if (settledSince == 0) {
            settledSince = now;
        }
        if (elapsed() > timeout) {
            FtbqInterpreter.LOGGER.warn("[autotest] timed out waiting for translations at step {}", step);
            return true;
        }
        return settledSince != 0 && now - settledSince >= SETTLE_MS;
    }

    private Quest pickQuest() {
        ClientQuestFile file = ClientQuestFile.INSTANCE;
        String wanted = System.getProperty("ftbqi.autotest.chapter", "");
        for (Chapter chapter : file.getVisibleChapters(file.self)) {
            if (!wanted.isEmpty() && !chapter.getFilename().equals(wanted)) {
                continue;
            }
            for (Quest q : chapter.getQuests()) {
                if (!q.description.isEmpty() && q.isVisible(file.self)) {
                    return q;
                }
            }
        }
        return null;
    }

    /** Logs chapter and quest titles as displayed (they go through the translation hook). */
    private void logTitles() {
        ClientQuestFile file = ClientQuestFile.INSTANCE;
        file.clearCachedData();
        StringBuilder sb = new StringBuilder();
        for (Chapter chapter : file.getVisibleChapters(file.self)) {
            sb.append("\n  chapter '").append(chapter.getTitle().getString()).append('\'');
            if (quest != null && chapter == quest.chapter) {
                for (Quest q : chapter.getQuests()) {
                    sb.append("\n    quest '").append(q.getTitle().getString()).append('\'');
                }
            }
        }
        FtbqInterpreter.LOGGER.info("[autotest] titles:{}", sb);
    }

    /** First singleplayer save in {@code run/saves} (its name depends on the game language), or null. */
    private static String findWorld(Minecraft mc) {
        Path saves = mc.gameDirectory.toPath().resolve("saves");
        if (!Files.isDirectory(saves)) {
            return null;
        }
        try (Stream<Path> dirs = Files.list(saves)) {
            return dirs.filter(d -> Files.isRegularFile(d.resolve("level.dat")))
                    .map(d -> d.getFileName().toString())
                    .sorted()
                    .findFirst()
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    private Quest pickImageQuest() {
        ClientQuestFile file = ClientQuestFile.INSTANCE;
        for (Chapter chapter : file.getVisibleChapters(file.self)) {
            for (Quest q : chapter.getQuests()) {
                if (q.isVisible(file.self) && q.description.stream().anyMatch(l -> l.contains("{image:"))
                        && q.description.stream().anyMatch(l -> !l.isBlank() && !l.contains("{"))) {
                    return q;
                }
            }
        }
        return null;
    }

    private void openBook() {
        if (quest != null) {
            ClientQuestFile.openGui(quest, true);
        } else {
            ClientQuestFile.openGui();
        }
    }

    private static Button findButton(Screen screen, String translationKey) {
        for (GuiEventListener l : screen.children()) {
            if (l instanceof Button b && b.getMessage().getContents() instanceof TranslatableContents tc
                    && tc.getKey().equals(translationKey)) {
                return b;
            }
        }
        return null;
    }

    private static void clientCommand(String command) {
        boolean handled = ClientCommandHandler.runCommand(command);
        FtbqInterpreter.LOGGER.info("[autotest] client command /{} handled={}", command, handled);
    }

    private static void runServerCommand(String command) {
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null || mc.player == null) {
            return;
        }
        UUID id = mc.player.getUUID();
        server.execute(() -> {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) {
                server.getCommands().performPrefixedCommand(p.createCommandSourceStack().withPermission(4), command);
            }
        });
        FtbqInterpreter.LOGGER.info("[autotest] /{}", command);
    }

    private static void setLanguage(String code) {
        Minecraft mc = Minecraft.getInstance();
        LanguageInfo info = mc.getLanguageManager().getLanguage(code);
        if (info == null) {
            FtbqInterpreter.LOGGER.warn("[autotest] unknown language {}", code);
            return;
        }
        FtbqInterpreter.LOGGER.info("[autotest] switching language to {}", code);
        mc.getLanguageManager().setSelected(info);
        mc.options.languageCode = code;
        mc.reloadResourcePacks();
    }

    private void shot(String name) {
        logStatus();
        Minecraft mc = Minecraft.getInstance();
        String file = "ftbqi-autotest-" + name + ".png";
        Screenshot.grab(mc.gameDirectory, file, mc.getMainRenderTarget(),
                msg -> FtbqInterpreter.LOGGER.info("[autotest] screenshot {}: {}", file, msg.getString()));
    }

    private static void logStatus() {
        TranslationManager m = ClientInterpreter.manager();
        TranslationService s = m.service();
        if (s == null) {
            FtbqInterpreter.LOGGER.info("[autotest] status: service=null");
            return;
        }
        FtbqInterpreter.LOGGER.info("[autotest] status: locale={} translating={} langs={} pending={} backoffs={} cache={}",
                s.activeLocale(), s.isTranslatingActiveLocale(), m.providerLanguages(), s.pendingCount(),
                s.providerBackoffs(), m.activeCacheSize());
    }
}
