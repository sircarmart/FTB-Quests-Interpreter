package com.curimz.ftbqinterpreter.core.text;

/**
 * Splits a raw FTB Quests string into translatable text runs and the formatting that must survive untouched
 * (format codes, {@code {...}} components, JSON structure, escapes, whitespace). Implemented in WP1.
 */
public interface TextProtector {

    /**
     * @param raw the exact string stored in the quest file (one title, subtitle or description line)
     * @return the protected form; {@link ProtectedText#isTranslatable()} is false when nothing should be
     *         sent to a translator (blank, {@code {@pagebreak}}, image line, pure translation key, ...)
     */
    ProtectedText protect(String raw);
}
