package com.curimz.ftbqinterpreter.core.text;

/** Small character helpers shared by the text package. */
final class TextUtil {

    private TextUtil() {
    }

    /** Java whitespace plus Unicode space separators (e.g. no-break space). */
    static boolean isWhitespace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    static boolean isBlank(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (!isWhitespace(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    static String strip(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && isWhitespace(s.charAt(start))) {
            start++;
        }
        while (end > start && isWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(start, end);
    }

    static String normalizeSpaces(String text) {
        return text.replace('\u00a0', ' ').replace('\u202f', ' ').replace('\u2007', ' ');
    }

    static boolean plausibleLetters(long source, long translated) {
        return source < 12 || (translated * 100 >= source * 35 && translated <= source * 3);
    }

    static long letterCount(String text) {
        // A single CJK character can carry more information than a single alphabetic letter.
        return text.codePoints().filter(Character::isLetter).mapToLong(cp -> switch (
                Character.UnicodeScript.of(cp)) {
            case HAN, HIRAGANA, KATAKANA, HANGUL -> 2;
            default -> 1;
        }).sum();
    }

    static boolean hasLetter(String s) {
        return s.codePoints().anyMatch(Character::isLetter);
    }

    static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == c) {
                n++;
            }
        }
        return n;
    }

    /** True when {@code translated} contains no more occurrences of any of {@code chars} than {@code original}. */
    static boolean noNewOccurrences(String original, String translated, char... chars) {
        for (char c : chars) {
            if (count(translated, c) > count(original, c)) {
                return false;
            }
        }
        return true;
    }

    /** ISO control characters (newlines, tabs, NUL...) and line/paragraph separators. */
    static boolean hasControlChar(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isISOControl(c) || c == ' ' || c == ' ') {
                return true;
            }
        }
        return false;
    }

    /**
     * Length of an {@code http://} / {@code https://} URL starting at {@code i}, or 0. The URL stops at
     * whitespace or any char in {@code stopChars}; common trailing sentence punctuation is excluded.
     */
    static int urlLength(String s, int i, String stopChars) {
        int schemeLen;
        if (s.startsWith("https://", i)) {
            schemeLen = 8;
        } else if (s.startsWith("http://", i)) {
            schemeLen = 7;
        } else {
            return 0;
        }
        int j = i + schemeLen;
        while (j < s.length()) {
            char c = s.charAt(j);
            if (isWhitespace(c) || Character.isISOControl(c) || stopChars.indexOf(c) >= 0) {
                break;
            }
            j++;
        }
        while (j > i + schemeLen && ".,;:!?)]'\"".indexOf(s.charAt(j - 1)) >= 0) {
            j--;
        }
        return j > i + schemeLen ? j - i : 0;
    }
}
