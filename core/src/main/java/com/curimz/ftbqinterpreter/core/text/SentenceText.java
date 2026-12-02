package com.curimz.ftbqinterpreter.core.text;

import com.curimz.ftbqinterpreter.core.text.MarkerStyle.Found;
import com.curimz.ftbqinterpreter.core.text.MarkerStyle.Kind;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Sentence-level form of a {@link FormattedText}: one segment per line (text between {@code \n} / control-char
 * tokens) in which every inline protected token is replaced by a marker, so the translator sees whole sentences
 * and may reorder the formatted words. {@link #fallback()} is the per-run {@link FormattedText}.
 *
 * <h2>Segments</h2>
 * A line's segment runs from its first to its last text run containing a letter; tokens, whitespace and
 * letter-less text outside that region stay verbatim, exactly as in the per-run form. Inside the region,
 * consecutive tokens form groups:
 * <ul>
 *   <li>a group of format codes ({@code &X}, {@code §X}, {@code &#RRGGBB}) opens a span that lasts until the next
 *       format group. If that next group only resets ({@code &r}) it is the span's close marker, otherwise the span
 *       closes with an empty marker and the next group opens its own span:
 *       {@code Craft a &6Witch's Cauldron&r to begin} → {@code Craft a <x1>Witch's Cauldron</x1> to begin};</li>
 *   <li>any other token ({@code {...}} component, URL) is a point marker ({@code <x2/>});</li>
 *   <li>a format group directly before the region and a reset directly after it are pulled in as the first open /
 *       last close when the region has markers anyway ({@code &dRead it!&r Then...} → {@code <x1>Read it!</x1>
 *       Then...}).</li>
 * </ul>
 * A line without inline tokens gets the same segment as the per-run form; a string with no markers at all is not
 * wrapped in a {@code SentenceText} (see {@link #of}).
 *
 * <h2>Restore</h2>
 * A translated segment must contain every marker exactly once (an empty close may be dropped), nothing that looks
 * like an unknown marker, and its spans properly nested; markers may be reordered. Whitespace the translator moves
 * around markers is normalised: spaces just inside a span move outside it, and a space on both sides of a marker
 * collapses to one. Each text piece then passes the same checks as a per-run segment (no new {@code &}, {@code §},
 * <code>&#123;</code>, <code>&#125;</code>, {@code \}, {@code <}, {@code >}, no control chars) and is escaped
 * for FTB; markers become their original tokens, byte-identical, in the translator's order. Finally the rebuilt
 * string is re-parsed the way FTB parses it and must yield exactly the emitted tokens and texts. Any failure makes
 * {@link #restore} return empty, and the caller retries with {@link #fallback()}.
 */
final class SentenceText extends AbstractProtectedText {

    /** Raw text or token emitted verbatim. */
    private record Fixed(String raw, String display, boolean token) {
    }

    /** Original text inside a region. */
    private record Text(String raw, String display) {
    }

    /** A marker and the tokens it stands for (empty for an empty close). */
    private record Mark(Kind kind, int id, List<String> tokens) {
        /** Stands for something displayed (URL, component), not just format codes: spacing around it matters. */
        boolean visible() {
            return !tokens.stream().allMatch(SentenceText::isFormat);
        }
    }

    /** One joined segment: texts and marks in source order. */
    private record Joined(List<Object> items, String rendered, String sourceText, Map<String, Mark> marks,
            Set<String> spaceBefore, Set<String> spaceAfter, boolean doubledWhitespace) {
    }

    /** Consecutive inline tokens of one class. */
    private record Group(List<String> tokens, boolean format, boolean resetOnly) {
    }

    private final FormattedText perRun;
    private final MarkerStyle style;
    /** {@link Fixed} and {@link Joined} parts in order. */
    private final List<Object> layout;
    private final List<Joined> joined;
    private final List<String> segments;

    private SentenceText(FormattedText perRun, MarkerStyle style, List<Object> layout, List<Joined> joined) {
        super(perRun.original());
        this.perRun = perRun;
        this.style = style;
        this.layout = layout;
        this.joined = joined;
        List<String> segs = new ArrayList<>();
        for (Joined j : joined) {
            segs.add(j.rendered());
        }
        this.segments = Collections.unmodifiableList(segs);
    }

    /**
     * @return the sentence-level form of {@code perRun}, or {@code perRun} itself when it has no inline tokens
     *         (nothing to join) or a marker could be confused with its text
     */
    static AbstractProtectedText of(FormattedText perRun, MarkerStyle style) {
        if (!perRun.isTranslatable()) {
            return perRun;
        }
        List<Object> pieces = perRun.sequence().pieces();
        List<Object> layout = new ArrayList<>();
        List<Joined> joined = new ArrayList<>();
        boolean anyMarker = false;
        int start = 0;
        for (int i = 0; i <= pieces.size(); i++) {
            if (i < pieces.size() && !isHard(pieces.get(i))) {
                continue;
            }
            List<Object> chunk = pieces.subList(start, i);
            Optional<Boolean> marked = chunk(chunk, style, layout, joined);
            if (marked.isEmpty()) {
                return perRun;
            }
            anyMarker |= marked.get();
            if (i < pieces.size()) {
                addFixed(layout, pieces.get(i));
            }
            start = i + 1;
        }
        if (!anyMarker || joined.isEmpty()) {
            return perRun;
        }
        return new SentenceText(perRun, style, List.copyOf(layout), List.copyOf(joined));
    }

    @Override
    public List<String> segments() {
        return segments;
    }

    @Override
    public Optional<ProtectedText> fallback() {
        return Optional.of(perRun);
    }

    @Override
    List<String> protectedTokens() {
        return perRun.protectedTokens();
    }

    // ---------------------------------------------------------------------------------------------- building

    /** Line breaks split segments: providers translate one line at a time. */
    private static boolean isHard(Object piece) {
        if (!(piece instanceof RunSequence.Token token)) {
            return false;
        }
        String raw = token.raw();
        return raw.equals("\\n") || (raw.length() == 1 && Character.isISOControl(raw.charAt(0)));
    }

    private static boolean isFormat(String token) {
        char c = token.charAt(0);
        return (c == '&' || c == '§') && (token.length() == 2 || (token.length() == 8 && token.charAt(1) == '#'));
    }

    private static boolean isReset(String token) {
        return token.length() == 2 && isFormat(token) && Character.toLowerCase(token.charAt(1)) == 'r';
    }

    private static void addFixed(List<Object> layout, Object piece) {
        if (piece instanceof RunSequence.Token token) {
            layout.add(new Fixed(token.raw(), token.raw(), true));
        } else {
            RunSequence.Run run = (RunSequence.Run) piece;
            layout.add(new Fixed(run.raw, run.display, false));
        }
    }

    private static int leadingWs(String s) {
        int n = 0;
        while (n < s.length() && TextUtil.isWhitespace(s.charAt(n))) {
            n++;
        }
        return n;
    }

    private static int trailingWs(String s) {
        int n = 0;
        while (n < s.length() && TextUtil.isWhitespace(s.charAt(s.length() - 1 - n))) {
            n++;
        }
        return n;
    }

    /**
     * Lays out one line. @return whether its segment has markers, or empty if this string cannot be joined
     * safely (then the per-run form is used as is)
     */
    private static Optional<Boolean> chunk(List<Object> chunk, MarkerStyle style, List<Object> layout,
            List<Joined> joined) {
        int first = -1;
        int last = -1;
        for (int j = 0; j < chunk.size(); j++) {
            if (chunk.get(j) instanceof RunSequence.Run run && TextUtil.hasLetter(run.display)) {
                if (first < 0) {
                    first = j;
                }
                last = j;
            }
        }
        if (first < 0) {
            chunk.forEach(p -> addFixed(layout, p));
            return Optional.of(false);
        }
        boolean inlineTokens = false;
        for (int j = first; j <= last; j++) {
            inlineTokens |= chunk.get(j) instanceof RunSequence.Token;
        }
        if (inlineTokens) {
            // Trailing punctuation after format codes ("...&r.") joins the sentence: translators add their own
            // full stop otherwise, and some scripts change it ("。").
            for (int j = last + 1; j < chunk.size(); j++) {
                Object piece = chunk.get(j);
                if (piece instanceof RunSequence.Token t) {
                    if (!isFormat(t.raw())) {
                        break;
                    }
                } else if (!TextUtil.isBlank(((RunSequence.Run) piece).display)) {
                    last = j;
                }
            }
        }
        RunSequence.Run firstRun = (RunSequence.Run) chunk.get(first);
        RunSequence.Run lastRun = (RunSequence.Run) chunk.get(last);
        int lead = leadingWs(firstRun.raw);
        int trail = trailingWs(lastRun.raw);
        String leadRaw = firstRun.raw.substring(0, lead);
        String trailRaw = lastRun.raw.substring(lastRun.raw.length() - trail);
        if (!firstRun.display.startsWith(leadRaw) || !lastRun.display.endsWith(trailRaw)) {
            return Optional.empty();
        }

        // Region entries: Text and Group, in order.
        List<Object> entries = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        for (int j = first; j <= last; j++) {
            Object piece = chunk.get(j);
            if (piece instanceof RunSequence.Token token) {
                pending.add(token.raw());
                continue;
            }
            flushGroups(pending, entries);
            RunSequence.Run run = (RunSequence.Run) piece;
            String raw = run.raw;
            String display = run.display;
            if (j == first) {
                raw = raw.substring(lead);
                display = display.substring(lead);
            }
            if (j == last) {
                raw = raw.substring(0, raw.length() - trail);
                display = display.substring(0, display.length() - trail);
            }
            if (!raw.isEmpty()) {
                entries.add(new Text(raw, display));
            }
        }
        boolean hasGroups = entries.stream().anyMatch(Group.class::isInstance);

        // Pull in a format group right before the region / a reset right after it (as first open / last close).
        int prefixEnd = first;
        Group leading = null;
        if (hasGroups && lead == 0) {
            int k = first;
            while (k > 0 && chunk.get(k - 1) instanceof RunSequence.Token t && isFormat(t.raw())) {
                k--;
            }
            if (k < first) {
                List<String> tokens = new ArrayList<>();
                for (int j = k; j < first; j++) {
                    tokens.add(((RunSequence.Token) chunk.get(j)).raw());
                }
                if (!tokens.stream().allMatch(SentenceText::isReset)) {
                    leading = new Group(tokens, true, false);
                    prefixEnd = k;
                }
            }
        }
        int suffixStart = last + 1;
        List<String> trailingReset = null;
        if (hasGroups && trail == 0) {
            int k = last + 1;
            while (k < chunk.size() && chunk.get(k) instanceof RunSequence.Token t && isReset(t.raw())) {
                k++;
            }
            boolean followedByFormat = k < chunk.size() && chunk.get(k) instanceof RunSequence.Token t
                    && isFormat(t.raw());
            if (k > last + 1 && !followedByFormat) {
                trailingReset = new ArrayList<>();
                for (int j = last + 1; j < k; j++) {
                    trailingReset.add(((RunSequence.Token) chunk.get(j)).raw());
                }
            }
        }
        if (leading != null) {
            entries.add(0, leading);
        }

        // Pair format groups into spans; everything else is a point.
        List<Object> items = new ArrayList<>();
        int nextId = 1;
        Mark open = null;
        boolean usedTrailing = false;
        for (Object e : entries) {
            if (e instanceof Text) {
                items.add(e);
                continue;
            }
            Group g = (Group) e;
            if (!g.format()) {
                items.add(new Mark(Kind.POINT, nextId++, g.tokens()));
                continue;
            }
            if (open != null) {
                items.add(new Mark(Kind.CLOSE, open.id(), g.resetOnly() ? g.tokens() : List.of()));
                open = null;
                if (g.resetOnly()) {
                    continue;
                }
            }
            if (g.resetOnly()) {
                items.add(new Mark(Kind.POINT, nextId++, g.tokens()));
            } else {
                open = new Mark(Kind.OPEN, nextId++, g.tokens());
                items.add(open);
            }
        }
        if (open != null) {
            usedTrailing = trailingReset != null;
            items.add(new Mark(Kind.CLOSE, open.id(), usedTrailing ? trailingReset : List.of()));
        }
        if (usedTrailing) {
            suffixStart = last + 1 + trailingReset.size();
        }
        if (!style.paired()) {
            items = toPoints(items);
        }

        // Render and check that the markers are unambiguous.
        StringBuilder rendered = new StringBuilder();
        StringBuilder sourceText = new StringBuilder();
        List<Found> expected = new ArrayList<>();
        Map<String, Mark> marks = new HashMap<>();
        for (Object item : items) {
            if (item instanceof Text text) {
                rendered.append(text.display());
                sourceText.append(text.display());
            } else {
                Mark m = (Mark) item;
                rendered.append(style.render(m.kind(), m.id()));
                expected.add(new Found(0, 0, m.kind(), m.id()));
                marks.put(key(m.kind(), m.id()), m);
            }
        }
        String seg = rendered.toString();
        List<Found> found = style.find(seg);
        if (found.size() != expected.size() || !seg.equals(TextUtil.strip(seg)) || TextUtil.hasControlChar(seg)) {
            return Optional.empty();
        }
        for (int i = 0; i < found.size(); i++) {
            if (found.get(i).kind() != expected.get(i).kind() || found.get(i).id() != expected.get(i).id()) {
                return Optional.empty();
            }
        }

        for (int j = 0; j < prefixEnd; j++) {
            addFixed(layout, chunk.get(j));
        }
        if (!leadRaw.isEmpty()) {
            layout.add(new Fixed(leadRaw, leadRaw, false));
        }
        // Markers with whitespace before / after them in the source (directly or across adjacent markers).
        Set<String> spaceBefore = new HashSet<>();
        Set<String> spaceAfter = new HashSet<>();
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i) instanceof Mark m) {
                int l = i - 1;
                while (l >= 0 && items.get(l) instanceof Mark) {
                    l--;
                }
                int r = i + 1;
                while (r < items.size() && items.get(r) instanceof Mark) {
                    r++;
                }
                if (l >= 0 && trailingWs(((Text) items.get(l)).display()) > 0) {
                    spaceBefore.add(key(m.kind(), m.id()));
                }
                if (r < items.size() && leadingWs(((Text) items.get(r)).display()) > 0) {
                    spaceAfter.add(key(m.kind(), m.id()));
                }
            }
        }
        boolean doubled = items.stream().anyMatch(it -> it instanceof Text t && hasDoubleWhitespace(t.display()));
        Joined j = new Joined(List.copyOf(items), seg, sourceText.toString(), Map.copyOf(marks),
                Set.copyOf(spaceBefore), Set.copyOf(spaceAfter), doubled);
        layout.add(j);
        joined.add(j);
        if (!trailRaw.isEmpty()) {
            layout.add(new Fixed(trailRaw, trailRaw, false));
        }
        for (int k = suffixStart; k < chunk.size(); k++) {
            addFixed(layout, chunk.get(k));
        }
        return Optional.of(!marks.isEmpty());
    }

    /** Splits pending tokens into format / other groups and appends them to {@code entries}. */
    private static void flushGroups(List<String> pending, List<Object> entries) {
        List<String> current = new ArrayList<>();
        Boolean currentFormat = null;
        for (String t : pending) {
            boolean f = isFormat(t);
            if (currentFormat != null && currentFormat != f) {
                entries.add(group(current, currentFormat));
                current = new ArrayList<>();
            }
            current.add(t);
            currentFormat = f;
        }
        if (!current.isEmpty()) {
            entries.add(group(current, currentFormat));
        }
        pending.clear();
    }

    private static Group group(List<String> tokens, boolean format) {
        return new Group(List.copyOf(tokens), format, format && tokens.stream().allMatch(SentenceText::isReset));
    }

    /** For point-only styles: opens and non-empty closes become points (renumbered), empty closes vanish. */
    private static List<Object> toPoints(List<Object> items) {
        List<Object> out = new ArrayList<>();
        int id = 1;
        for (Object item : items) {
            if (item instanceof Mark m) {
                if (!m.tokens().isEmpty()) {
                    out.add(new Mark(Kind.POINT, id++, m.tokens()));
                }
            } else {
                out.add(item);
            }
        }
        return out;
    }

    private static String key(Kind kind, int id) {
        return kind.name() + id;
    }

    // ---------------------------------------------------------------------------------------------- restoring

    @Override
    Optional<String> rebuild(List<String> translatedSegments) {
        StringBuilder raw = new StringBuilder(original().length() + 16);
        RunSequence.Builder expected = new RunSequence.Builder();
        int k = 0;
        for (Object part : layout) {
            if (part instanceof Fixed f) {
                raw.append(f.raw());
                if (f.token()) {
                    expected.token(f.raw());
                } else {
                    expected.text(f.raw(), f.display());
                }
                continue;
            }
            Joined j = (Joined) part;
            if (!restoreSegment(j, translatedSegments.get(k++), raw, expected)) {
                return Optional.empty();
            }
        }
        String result = raw.toString();
        if (result.equals(original())) {
            return Optional.of(result);
        }
        RunSequence want = expected.build();
        FormattedText reparsed = FormattedText.parse(result);
        if (reparsed.isMalformed() || !reparsed.sequence().tokens().equals(want.tokens())
                || !reparsed.sequence().runDisplays().equals(want.runDisplays())) {
            return Optional.empty();
        }
        return Optional.of(result);
    }

    private boolean restoreSegment(Joined j, String translated, StringBuilder raw, RunSequence.Builder expected) {
        if (translated.equals(j.rendered())) {
            for (Object item : j.items()) {
                if (item instanceof Text text) {
                    raw.append(text.raw());
                    expected.text(text.raw(), text.display());
                } else {
                    emitTokens((Mark) item, raw, expected);
                }
            }
            return true;
        }
        Optional<Parsed> parsed = parse(j, translated);
        if (parsed.isEmpty()) {
            return false;
        }
        List<String> texts = parsed.get().texts();
        List<Mark> order = parsed.get().marks();
        String all = String.join("", texts);
        if (TextUtil.isBlank(all) || TextUtil.hasControlChar(all)
                || !TextUtil.noNewOccurrences(j.sourceText(), all, '&', '§', '{', '}', '\\', '<', '>')) {
            return false;
        }
        boolean escapeMode = perRun.escapeMode();
        for (int i = 0; i < texts.size(); i++) {
            String text = texts.get(i);
            if (!text.isEmpty()) {
                String enc = FormattedText.escape(text, escapeMode);
                raw.append(enc);
                expected.text(enc, text);
            }
            if (i < order.size()) {
                emitTokens(order.get(i), raw, expected);
            }
        }
        return true;
    }

    private static void emitTokens(Mark m, StringBuilder raw, RunSequence.Builder expected) {
        for (String token : m.tokens()) {
            raw.append(token);
            expected.token(token);
        }
    }

    /** A validated translation: {@code texts.size() == marks.size() + 1}, whitespace normalised. */
    private record Parsed(List<String> texts, List<Mark> marks) {
    }

    private Optional<Parsed> parse(Joined j, String translated) {
        List<Found> found = style.find(translated);
        List<Mark> order = new ArrayList<>(found.size());
        Set<String> seen = new HashSet<>();
        for (Found f : found) {
            String key = key(f.kind(), f.id());
            Mark m = j.marks().get(key);
            if (m == null || !seen.add(key)) {
                return Optional.empty(); // unknown or duplicated marker
            }
            order.add(m);
        }
        Set<Integer> droppedEmptyCloses = new HashSet<>();
        for (Map.Entry<String, Mark> e : j.marks().entrySet()) {
            if (!seen.contains(e.getKey())) {
                Mark m = e.getValue();
                if (m.kind() != Kind.CLOSE || !m.tokens().isEmpty()) {
                    return Optional.empty(); // missing marker
                }
                droppedEmptyCloses.add(m.id());
            }
        }
        Deque<Integer> stack = new ArrayDeque<>();
        for (Mark m : order) {
            if (m.kind() == Kind.OPEN) {
                stack.push(m.id());
            } else if (m.kind() == Kind.CLOSE) {
                while (!stack.isEmpty() && stack.peek() != m.id() && droppedEmptyCloses.contains(stack.peek())) {
                    stack.pop();
                }
                if (stack.isEmpty() || stack.peek() != m.id()) {
                    return Optional.empty(); // close before open, or crossing spans
                }
                stack.pop();
            }
        }
        for (Integer id : stack) {
            if (!droppedEmptyCloses.contains(id)) {
                return Optional.empty();
            }
        }

        List<String> texts = new ArrayList<>(found.size() + 1);
        int pos = 0;
        for (Found f : found) {
            texts.add(translated.substring(pos, f.start()));
            pos = f.end();
        }
        texts.add(translated.substring(pos));
        normaliseWhitespace(texts, order, !j.doubledWhitespace());
        dropSpacesBeforePunctuation(texts, order, j);
        unglue(texts, order, j);
        return Optional.of(new Parsed(texts, order));
    }

    private static boolean isOpeningPunctuation(int cp) {
        return "([{¿¡«„“‘\"'".indexOf(cp) >= 0;
    }

    private static boolean isClosingPunctuation(int cp) {
        return ".,;:!?)]}»”’…%\"'".indexOf(cp) >= 0;
    }

    /**
     * Drops whitespace the translator put between a format-code marker and closing punctuation after it (or opening
     * punctuation before it) where the source had none: {@code "tasty </x2> ."} → {@code "tasty</x2>."}.
     */
    private static void dropSpacesBeforePunctuation(List<String> texts, List<Mark> order, Joined j) {
        for (int i = 0; i < order.size(); i++) {
            Mark m = order.get(i);
            if (m.visible()) {
                continue;
            }
            String key = key(m.kind(), m.id());
            String after = texts.get(i + 1);
            int n = leadingWs(after);
            if (!j.spaceAfter().contains(key) && n > 0 && n < after.length()
                    && isClosingPunctuation(after.codePointAt(n))) {
                texts.set(i + 1, after.substring(n));
            }
            String before = texts.get(i);
            n = trailingWs(before);
            if (!j.spaceBefore().contains(key) && n > 0 && n < before.length()
                    && isOpeningPunctuation(before.codePointBefore(before.length() - n))) {
                texts.set(i, before.substring(0, before.length() - n));
            }
        }
    }

    /** Could sit right before a space: not whitespace, not an opening bracket/quote, not a space-less script. */
    private static boolean canPrecedeSpace(int cp) {
        return !Character.isWhitespace(cp) && !Character.isSpaceChar(cp) && !isOpeningPunctuation(cp)
                && !isSpacelessScript(cp);
    }

    /** Could sit right after a space: not whitespace, not closing punctuation, not a space-less script. */
    private static boolean canFollowSpace(int cp) {
        return !Character.isWhitespace(cp) && !Character.isSpaceChar(cp) && !isClosingPunctuation(cp)
                && !isSpacelessScript(cp);
    }

    /**
     * Re-inserts a space where the translator glued text to markers (adjacent markers count as one) that had
     * whitespace next to them in the source: for format codes only when the text on both sides is glued together,
     * for a visible token (URL, component) on each side separately. Never next to brackets/punctuation that do not
     * take a space on that side, nor in scripts written without spaces (CJK, Thai...).
     */
    private static void unglue(List<String> texts, List<Mark> order, Joined j) {
        int i = 0;
        while (i < order.size()) {
            int k = i;
            while (k + 1 < order.size() && texts.get(k + 1).isEmpty()) {
                k++;
            }
            boolean visible = false;
            boolean spaceBefore = false;
            boolean spaceAfter = false;
            for (int m = i; m <= k; m++) {
                String key = key(order.get(m).kind(), order.get(m).id());
                visible |= order.get(m).visible();
                spaceBefore |= j.spaceBefore().contains(key);
                spaceAfter |= j.spaceAfter().contains(key);
            }
            String before = texts.get(i);
            String after = texts.get(k + 1);
            boolean wordBefore = !before.isEmpty() && canPrecedeSpace(before.codePointBefore(before.length()));
            boolean wordAfter = !after.isEmpty() && canFollowSpace(after.codePointAt(0));
            if (visible) {
                if (spaceBefore && wordBefore) {
                    texts.set(i, before + " ");
                }
                if (spaceAfter && wordAfter) {
                    texts.set(k + 1, " " + after);
                }
            } else if ((spaceBefore || spaceAfter) && wordBefore && wordAfter) {
                if (order.get(i).kind() == Kind.OPEN) {
                    texts.set(i, before + " ");
                } else {
                    texts.set(k + 1, " " + after);
                }
            }
            i = k + 1;
        }
    }

    private static boolean hasDoubleWhitespace(String s) {
        for (int i = 1; i < s.length(); i++) {
            if (TextUtil.isWhitespace(s.charAt(i)) && TextUtil.isWhitespace(s.charAt(i - 1))) {
                return true;
            }
        }
        return false;
    }

    /** Scripts written without spaces between words (and CJK punctuation). */
    private static boolean isSpacelessScript(int cp) {
        if (cp >= 0x3000 && cp <= 0x303F || cp >= 0xFF00 && cp <= 0xFFEF) {
            return true; // CJK symbols and punctuation, full-width forms
        }
        return switch (Character.UnicodeScript.of(cp)) {
            case HAN, HIRAGANA, KATAKANA, THAI, LAO, KHMER, MYANMAR, TIBETAN -> true;
            default -> false;
        };
    }

    /**
     * Unless the source itself has doubled whitespace, a whitespace run next to a marker shrinks to one char.
     * Spaces just inside a span move outside it; a space on both sides of format-code markers collapses into the
     * first (around a visible token, such as a URL, both stay); the segment is trimmed.
     */
    private static void normaliseWhitespace(List<String> texts, List<Mark> order, boolean collapseRuns) {
        if (collapseRuns) {
            for (int i = 0; i < texts.size(); i++) {
                String t = texts.get(i);
                int lead = leadingWs(t);
                if (i > 0 && lead > 1) {
                    t = t.charAt(0) + t.substring(lead);
                }
                int trail = trailingWs(t);
                if (i < order.size() && trail > 1 && trail < t.length()) {
                    t = t.substring(0, t.length() - trail + 1);
                }
                texts.set(i, t);
            }
        }
        for (int i = 0; i < order.size(); i++) {
            String before = texts.get(i);
            String after = texts.get(i + 1);
            Kind kind = order.get(i).kind();
            if (kind == Kind.OPEN) {
                int n = leadingWs(after);
                if (n > 0) {
                    String ws = after.substring(0, n);
                    texts.set(i + 1, after.substring(n));
                    if (trailingWs(before) == 0) {
                        texts.set(i, before + ws);
                    }
                }
            } else if (kind == Kind.CLOSE) {
                int n = trailingWs(before);
                if (n > 0) {
                    String ws = before.substring(before.length() - n);
                    texts.set(i, before.substring(0, before.length() - n));
                    if (leadingWs(after) == 0) {
                        texts.set(i + 1, ws + after);
                    }
                }
            }
        }
        boolean prevWs = true; // segment start: drops leading whitespace
        for (int i = 0; i < texts.size(); i++) {
            if (i > 0 && order.get(i - 1).visible()) {
                prevWs = false;
            }
            String t = texts.get(i);
            if (prevWs) {
                t = t.substring(leadingWs(t));
                texts.set(i, t);
            }
            if (!t.isEmpty()) {
                prevWs = trailingWs(t) > 0;
            }
        }
        for (int i = texts.size() - 1; i >= 0; i--) {
            String t = texts.get(i);
            t = t.substring(0, t.length() - trailingWs(t));
            texts.set(i, t);
            if (!t.isEmpty() || (i > 0 && order.get(i - 1).visible())) {
                break;
            }
        }
    }
}
