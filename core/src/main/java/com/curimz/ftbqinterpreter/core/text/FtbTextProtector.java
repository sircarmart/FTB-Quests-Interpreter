package com.curimz.ftbqinterpreter.core.text;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * {@link TextProtector} for FTB Quests / FTB Library 1902 raw text. Stateless and thread-safe.
 *
 * <h2>Classification</h2>
 * <ul>
 *   <li>Blank / whitespace-only → not translatable.</li>
 *   <li>Matches <code>^[&#123;\[]\s*"</code> (same test as FTB's {@code TextUtils.parseRawText}) → raw JSON text
 *       component: only literal text values are translated, the rest of the JSON is kept byte-identical
 *       (see {@link JsonComponentText}). Invalid JSON → not translatable (FTB shows an error for it anyway).</li>
 *   <li>Anything else → FTB formatted text (see {@link FormattedText}), tokenized exactly like FTB Library's
 *       {@code TextComponentParser}: {@code &X}/{@code §X} codes, {@code &#RRGGBB}, every {@code {...}}
 *       sub-component ({@code {image:...}}, {@code {@pagebreak}}, {@code {open_url:...}}, translation keys,
 *       custom parsers — all opaque in v1), {@code \n} newlines and {@code http(s)://} URLs are protected
 *       tokens; {@code \}-escapes are decoded into the text sent to the translator.</li>
 * </ul>
 * A plain string that FTB itself fails to parse (bad {@code &} code, nested <code>&#123;</code>...) renders
 * as a red error message, so it is not translatable either. Note that FTB's JSON test needs a quote right
 * after the opening bracket: {@code [{"text":...}]} is <em>not</em> JSON to FTB, {@code ["",{...}]} is.
 * A string whose text runs contain no letters at all (pagebreak, image line, pure {@code {key}} line,
 * numbers/punctuation only) is not translatable.
 *
 * <h2>Segmentation</h2>
 * Protected tokens split the string into runs; every run containing a letter is one segment, sent with its
 * leading/trailing whitespace trimmed (the whitespace is re-added verbatim on restore). Runs are <em>not</em>
 * merged across format codes with inert markers: free machine-translation endpoints move, translate, drop or
 * duplicate such markers often enough that a robust fallback would need a second round-trip, which the
 * {@link ProtectedText} contract (fixed segments) does not allow. Per-run segments cost some sentence
 * context ({@code "unlocks &6once all quests are done&r."} becomes two segments) but can never misplace a
 * code. This can be revisited with a marker protocol once provider behaviour is measured.
 *
 * <h2>Restore validation</h2>
 * {@link ProtectedText#restore} returns empty (caller keeps the original) when the segment count differs,
 * a translation is null/blank or contains control characters, or it contains more {@code &}, {@code §},
 * <code>&#123;</code> or <code>&#125;</code> than the source segment (i.e. it would inject codes or components). Surviving
 * literal {@code &}/{@code §}/<code>&#123;</code>/<code>&#125;</code> are re-escaped with {@code \} (FTB honours {@code \} before
 * them); a backslash is only accepted if the source segment had as many. Finally the rebuilt string is
 * re-tokenized the way FTB parses it and must yield the exact same protected tokens in the same order, with
 * every text run displaying exactly the intended translation (for JSON: strictly valid JSON with an identical
 * skeleton). An unchanged segment is always restored from its original raw bytes, so an identity translation
 * reproduces the input exactly.
 */
public final class FtbTextProtector implements TextProtector {

    /** FTB Quests' own JSON detection ({@code dev.ftb.mods.ftbquests.util.TextUtils.JSON_TEXT_PATTERN}). */
    static final Pattern JSON_TEXT_PATTERN = Pattern.compile("^[{\\[]\\s*\"");

    @Override
    public ProtectedText protect(String raw) {
        Objects.requireNonNull(raw, "raw");
        if (TextUtil.isBlank(raw)) {
            return new UntranslatableText(raw);
        }
        AbstractProtectedText result;
        if (JSON_TEXT_PATTERN.matcher(raw).find()) {
            result = JsonComponentText.parse(raw).map(AbstractProtectedText.class::cast).orElse(null);
        } else {
            FormattedText formatted = FormattedText.parse(raw);
            result = formatted.isMalformed() ? null : formatted;
        }
        if (result == null || !result.isTranslatable()) {
            return new UntranslatableText(raw);
        }
        return result;
    }
}
