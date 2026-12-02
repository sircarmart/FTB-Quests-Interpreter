package com.curimz.ftbqinterpreter.forge.client;

import com.curimz.ftbqinterpreter.core.service.TranslationService;
import com.mojang.brigadier.CommandDispatcher;
import java.util.Map;
import java.util.StringJoiner;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

/** Client-side {@code /ftbqi status | cache clear | reload}. */
final class ClientCommands {

    private static final String KEY = "ftbquests_interpreter.command.";

    private ClientCommands() {
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher, TranslationManager manager,
            QuestRefresher refresher) {
        dispatcher.register(Commands.literal("ftbqi")
                .then(Commands.literal("status").executes(ctx -> {
                    status(ctx.getSource(), manager);
                    return 1;
                }))
                .then(Commands.literal("cache").then(Commands.literal("clear").executes(ctx -> {
                    TranslationService s = manager.service();
                    String locale = s == null ? null : s.activeLocale();
                    if (s == null || locale == null) {
                        ctx.getSource().sendFailure(Component.translatable(KEY + "cache.nothing"));
                        return 0;
                    }
                    manager.clearActiveCache().thenRun(() -> {
                        refresher.requestImmediateRefresh();
                        reply(Component.translatable(KEY + "cache.cleared", locale));
                    });
                    return 1;
                })))
                .then(Commands.literal("reload").executes(ctx -> {
                    manager.rebuild().thenRun(() -> {
                        refresher.requestImmediateRefresh();
                        reply(Component.translatable(KEY + "reload.done"));
                    });
                    return 1;
                })));
    }

    private static void status(CommandSourceStack source, TranslationManager manager) {
        ClientConfig.Values cfg = manager.config();
        TranslationService s = manager.service();
        if (!cfg.enabled() || s == null) {
            source.sendSuccess(Component.translatable(KEY + "status.disabled").withStyle(ChatFormatting.YELLOW), false);
            return;
        }
        String locale = s.activeLocale() == null ? String.valueOf(manager.gameLocale()) : s.activeLocale();
        if (s.isTranslatingActiveLocale()) {
            source.sendSuccess(Component.translatable(KEY + "status.locale", locale,
                    join(manager.providerLanguages())), false);
        } else {
            source.sendSuccess(Component.translatable(KEY + "status.not_translated", locale)
                    .withStyle(ChatFormatting.YELLOW), false);
        }
        source.sendSuccess(Component.translatable(KEY + "status.pending", s.pendingCount()), false);
        Map<String, Long> backoffs = s.providerBackoffs();
        if (!backoffs.isEmpty()) {
            StringJoiner j = new StringJoiner(", ");
            backoffs.forEach((id, ms) -> j.add(id + " " + Math.max(1, (ms + 999) / 1000) + "s"));
            source.sendSuccess(Component.translatable(KEY + "status.backoff", j.toString())
                    .withStyle(ChatFormatting.GOLD), false);
        }
        int size = manager.activeCacheSize();
        if (size >= 0) {
            source.sendSuccess(Component.translatable(KEY + "status.cache", size,
                    manager.cacheDir().resolve(s.activeLocale() + ".json").toString()), false);
        }
    }

    private static String join(Map<String, String> langs) {
        StringJoiner j = new StringJoiner(", ");
        langs.forEach((id, lang) -> j.add(id + "=" + lang));
        return j.toString();
    }

    private static void reply(Component message) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.player != null) {
                mc.player.displayClientMessage(message, false);
            }
        });
    }
}
