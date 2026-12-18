package com.curimz.ftbqinterpreter.core.text;

/**
 * Shared rule for accepting an empty translation of a short source segment (e.g. the article "The" in a
 * language that has no articles). Deliberately conservative: only a single short word consisting solely of
 * letters may translate to nothing.
 */
public final class EmptyTranslationPolicy {

    private static final int MAX_LENGTH = 4;

    private EmptyTranslationPolicy() {
    }

    /** True when {@code source} is a single all-letter word of at most 4 characters. */
    public static boolean acceptsEmptyTranslation(String source) {
        if (source == null) {
            return false;
        }
        String s = TextUtil.strip(source);
        if (s.isEmpty() || s.length() > MAX_LENGTH) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isLetter(c)) {
                return false;
            }
        }
        return true;
    }
}
