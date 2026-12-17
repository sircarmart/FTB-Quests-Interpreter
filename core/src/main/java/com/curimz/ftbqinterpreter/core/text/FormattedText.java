package com.curimz.ftbqinterpreter.core.text;

import java.util.List;
import java.util.Optional;

/**
 * A plain (non-JSON) FTB Quests string, tokenized exactly like FTB Library 1902's
 * {@code TextComponentParser}:
 * <ul>
 *   <li>The two-character sequence {@code \n} is always a newline (FTB replaces it before parsing).</li>
 *   <li>If the string contains no <code>&#123;</code>, {@code &} or {@code §} the parser takes it literally (backslashes
 *       included) — "literal mode".</li>
 *   <li>Otherwise ("escape mode") a char is escaped when the <em>raw</em> previous char is {@code \}; an
 *       unescaped {@code \} is dropped; unescaped {@code &X}/{@code §X} is a format code, {@code &#RRGGBB} a hex
 *       colour, and {@code {...}} a sub-component closed by the first <code>&#125;</code>.</li>
 * </ul>
 * Format codes, hex colours, sub-components, newlines (and any other control char) and {@code http(s)://} URLs
 * are protected tokens.
 *
 * <p>Strings FTB 1902 rejects with a {@code BadFormatException} — and therefore renders as a red error message
 * instead of the text — are flagged {@link #isMalformed() malformed}: {@code &}/{@code §} at the end, followed by
 * a space or an unknown code, a hex colour with fewer than 6 chars, a <code>&#123;</code> at the end or nested
 * inside a sub-component. A hex colour whose 6 chars are not all hex digits is flagged too (FTB silently drops
 * the colour; such a "colour" could swallow an escape and is never intended). Upper-case codes ({@code &A}) are accepted as codes (FTB 1902 itself only knows
 * lower-case ones, but translating such a line cannot make it worse).
 */
final class FormattedText extends AbstractProtectedText {

    /** Format code characters accepted after {@code &} / {@code §} (case-insensitive). */
    private static final String CODES = "0123456789abcdefklmnor";

    private final RunSequence sequence;
    private final boolean escapeMode;
    private final boolean malformed;

    private FormattedText(String original, RunSequence sequence, boolean escapeMode, boolean malformed) {
        super(original);
        this.sequence = sequence;
        this.escapeMode = escapeMode;
        this.malformed = malformed;
    }

    /** True when FTB would display a parse error instead of this text. */
    boolean isMalformed() {
        return malformed;
    }

    private static boolean isHexColour(String raw, int from, int to) {
        if (to - from != 6) {
            return false;
        }
        for (int j = from; j < to; j++) {
            if (Character.digit(raw.charAt(j), 16) < 0) {
                return false;
            }
        }
        return true;
    }

    static boolean isEscapeMode(String raw) {
        return raw.indexOf('{') >= 0 || raw.indexOf('&') >= 0 || raw.indexOf('\u00a7') >= 0;
    }

    static FormattedText parse(String raw) {
        boolean escapeMode = isEscapeMode(raw);
        RunSequence.Builder b = new RunSequence.Builder();
        boolean malformed = false;
        boolean prevBackslash = false;
        int len = raw.length();
        int i = 0;
        while (i < len) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < len && raw.charAt(i + 1) == 'n') {
                b.token("\\n");
                i += 2;
                prevBackslash = false;
                continue;
            }
            if (Character.isISOControl(c)) {
                b.token(String.valueOf(c));
                i++;
                prevBackslash = false;
                continue;
            }
            if (!prevBackslash) {
                int url = TextUtil.urlLength(raw, i, escapeMode ? "\\{}&\u00a7" : "\\");
                if (url > 0) {
                    b.token(raw.substring(i, i + url));
                    i += url;
                    prevBackslash = false;
                    continue;
                }
            }
            if (!escapeMode) {
                b.text(c);
                i++;
                continue;
            }
            if (!prevBackslash && (c == '&' || c == '\u00a7')) {
                int end;
                if (i + 1 >= len) {
                    end = len;
                    malformed = true;
                } else if (raw.charAt(i + 1) == '#') {
                    end = Math.min(len, i + 8);
                    malformed |= !isHexColour(raw, i + 2, end);
                } else {
                    end = i + 2;
                    malformed |= CODES.indexOf(Character.toLowerCase(raw.charAt(i + 1))) < 0;
                }
                String token = raw.substring(i, end);
                b.token(token);
                prevBackslash = token.charAt(token.length() - 1) == '\\';
                i = end;
                continue;
            }
            if (!prevBackslash && c == '{') {
                int close = raw.indexOf('}', i + 1);
                int end = close < 0 ? len : close + 1;
                int nested = raw.indexOf('{', i + 1);
                malformed |= i == len - 1 || (nested >= 0 && nested < end);
                String token = raw.substring(i, end);
                b.token(token);
                prevBackslash = token.charAt(token.length() - 1) == '\\';
                i = end;
                continue;
            }
            if (c == '\\' && !prevBackslash) {
                b.text("\\", "");
            } else {
                b.text(c);
            }
            prevBackslash = c == '\\';
            i++;
        }
        return new FormattedText(raw, b.build(), escapeMode, malformed);
    }

    @Override
    public List<String> segments() {
        return sequence.segments();
    }

    @Override
    List<String> protectedTokens() {
        return sequence.tokens();
    }

    @Override
    Optional<String> rebuild(List<String> translatedSegments) {
        Optional<RunSequence.Rebuilt> rebuilt = sequence.rebuild(translatedSegments, 0, this::encode);
        if (rebuilt.isEmpty()) {
            return Optional.empty();
        }
        String result = rebuilt.get().raw();
        if (result.equals(original())) {
            return Optional.of(result);
        }
        // Re-parse exactly as FTB will: the same protected tokens, in order, and every run displaying precisely
        // the intended text. This catches every escape interaction (e.g. FTB's non-compositional "\\" handling).
        RunSequence reparsed = parse(result).sequence;
        if (!reparsed.tokens().equals(protectedTokens())
                || !reparsed.runDisplays().equals(rebuilt.get().runDisplays())) {
            return Optional.empty();
        }
        return Optional.of(result);
    }

    private Optional<String> encode(String originalSegment, String translated) {
        String t = TextUtil.strip(translated);
        if (TextUtil.hasControlChar(t)
                || (t.isEmpty() && !EmptyTranslationPolicy.acceptsEmptyTranslation(originalSegment))) {
            return Optional.empty();
        }
        // Nothing that could form new syntax: '&', '§', '{', '}' and '\' may only survive from the source.
        if (!TextUtil.noNewOccurrences(originalSegment, t, '&', '§', '{', '}', '\\')) {
            return Optional.empty();
        }
        return Optional.of(escape(t, escapeMode));
    }

    /** The parsed tokens and runs. */
    RunSequence sequence() {
        return sequence;
    }

    /** False in FTB's "literal mode" (no <code>&#123;</code>, {@code &} or {@code §}): backslashes are literal. */
    boolean escapeMode() {
        return escapeMode;
    }

    /**
     * Raw form of display text {@code t} spliced between tokens. In escape mode literal {@code &}, {@code §},
     * <code>&#123;</code>, <code>&#125;</code> and backslashes are escaped; in literal mode FTB shows the string
     * as-is (callers' re-parse checks guard sequences like a backslash followed by {@code n}).
     */
    static String escape(String t, boolean escapeMode) {
        if (!escapeMode) {
            return t;
        }
        // Inverse of FTB's decoding: a char is escaped iff the previous RAW char is '\'. So after a literal
        // backslash (raw "\\") the next char is already escaped and must be emitted bare.
        StringBuilder out = new StringBuilder(t.length() + 8);
        boolean escaped = false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (escaped) {
                out.append(c);
                escaped = c == '\\';
            } else if (c == '\\') {
                out.append("\\\\");
                escaped = true;
            } else {
                if (c == '&' || c == '§' || c == '{' || c == '}') {
                    out.append('\\');
                }
                out.append(c);
            }
        }
        return out.toString();
    }
}
