package com.curimz.ftbqinterpreter.forge.mixin;

import com.curimz.ftbqinterpreter.forge.client.ClientInterpreter;
import dev.ftb.mods.ftbquests.util.TextUtils;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * {@code TextUtils.parseRawText(String)} is the single point through which FTB Quests turns stored quest text
 * (titles, subtitles, description lines, chapter subtitles, image hover text, lock message) into Components.
 * We swap the raw string for its translation before it is parsed; the stored quest data is never modified.
 */
@Mixin(value = TextUtils.class, remap = false)
public abstract class TextUtilsMixin {

    @ModifyVariable(method = "parseRawText", at = @At("HEAD"), argsOnly = true, remap = false)
    private static String ftbqi$translate(String raw) {
        return ClientInterpreter.translateForDisplay(raw);
    }
}
