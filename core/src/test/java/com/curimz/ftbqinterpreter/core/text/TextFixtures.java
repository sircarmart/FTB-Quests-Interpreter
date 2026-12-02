package com.curimz.ftbqinterpreter.core.text;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Synthetic fixtures ({@code fixtures/ftb-text-fixtures.json}) and fake translators shared by text tests. */
final class TextFixtures {

    /**
     * One fixture: expected per-run segments, or {@code null} when the string must not be translatable, and the
     * expected sentence-level segments ({@code "joined"}; same as {@code segments} when the string has no inline
     * tokens and therefore no sentence form).
     */
    record Fixture(String note, String raw, List<String> segments, List<String> joined) {
        @Override
        public String toString() {
            return note;
        }
    }

    static final UnaryOperator<String> IDENTITY = s -> s;
    static final UnaryOperator<String> UPPER = s -> s.toUpperCase(Locale.ROOT);

    /** Any {@link MarkerStyle#TAGS} marker, as the parser accepts it. */
    static final Pattern MARKER = Pattern.compile("<\\s*/?\\s*[xX]\\s*\\d{1,3}\\s*/?\\s*>");

    private TextFixtures() {
    }

    static List<Fixture> load() {
        try (InputStream in = TextFixtures.class.getResourceAsStream("/fixtures/ftb-text-fixtures.json")) {
            if (in == null) {
                throw new IllegalStateException("fixtures/ftb-text-fixtures.json missing");
            }
            JsonArray array = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonArray();
            List<Fixture> fixtures = new ArrayList<>();
            for (JsonElement e : array) {
                JsonObject o = e.getAsJsonObject();
                List<String> segments = strings(o, "segments");
                List<String> joined = o.has("joined") ? strings(o, "joined") : segments;
                fixtures.add(new Fixture(o.get("note").getAsString(), o.get("raw").getAsString(), segments, joined));
            }
            return fixtures;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> strings(JsonObject o, String key) {
        if (!o.has(key)) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (JsonElement s : o.getAsJsonArray(key)) {
            out.add(s.getAsString());
        }
        return out;
    }

    static List<String> translateAll(ProtectedText p, UnaryOperator<String> translator) {
        List<String> out = new ArrayList<>();
        for (String s : p.segments()) {
            out.add(translator.apply(s));
        }
        return out;
    }

    static List<String> tokens(ProtectedText p) {
        return ((AbstractProtectedText) p).protectedTokens();
    }

    /** The per-run form: the fallback of a sentence-level form, else the text itself. */
    static ProtectedText perRun(ProtectedText p) {
        return p.fallback().orElse(p);
    }

    static List<String> sorted(List<String> list) {
        List<String> out = new ArrayList<>(list);
        Collections.sort(out);
        return out;
    }

    // ------------------------------------------------------------------------- marker-aware fake translators

    /** Upper-cases the text and adds a space on both sides of every marker. */
    static final UnaryOperator<String> SPACEY = s -> {
        Matcher m = MARKER.matcher(s.toUpperCase(Locale.ROOT));
        return m.replaceAll(r -> " " + Matcher.quoteReplacement(r.group()) + " ");
    };

    /** Removes all whitespace next to markers (gluing words), and upper-cases the text. */
    static final UnaryOperator<String> GLUED = s -> s.toUpperCase(Locale.ROOT)
            .replaceAll("\\s*(<\\s*/?\\s*X\\s*\\d{1,3}\\s*/?\\s*>)\\s*", "$1");

    /**
     * Upper-cases and reverses the order of the top-level units of a segment (words, whole spans with their
     * content, point markers), joining them with single spaces: markers move, nesting stays proper.
     */
    static final UnaryOperator<String> REVERSED = s -> {
        List<String> units = units(s.toUpperCase(Locale.ROOT));
        Collections.reverse(units);
        return String.join(" ", units);
    };

    /** Top-level units of a segment: whitespace-separated words, {@code <xN>…</xN>} spans, other markers. */
    static List<String> units(String s) {
        List<String> units = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            if (Character.isWhitespace(s.charAt(i))) {
                i++;
                continue;
            }
            Matcher m = MARKER.matcher(s);
            if (m.find(i) && m.start() == i) {
                String tag = m.group();
                if (tag.contains("/")) {
                    units.add(tag); // point (a lone close cannot occur at top level)
                    i = m.end();
                    continue;
                }
                String close = "</" + tag.substring(1);
                int end = s.indexOf(close, m.end());
                units.add(s.substring(i, end + close.length()));
                i = end + close.length();
                continue;
            }
            int j = i;
            while (j < s.length() && !Character.isWhitespace(s.charAt(j))) {
                Matcher n = MARKER.matcher(s);
                if (n.find(j) && n.start() == j) {
                    break;
                }
                j++;
            }
            units.add(s.substring(i, j));
            i = j;
        }
        return units;
    }

    /** Damaged marker translations of one segment that a sentence form must reject (empty when not applicable). */
    static List<String> corruptions(String segment) {
        List<String> out = new ArrayList<>();
        String up = segment.toUpperCase(Locale.ROOT);
        Matcher m = MARKER.matcher(up);
        if (!m.find()) {
            return out;
        }
        String first = m.group();
        out.add(up.substring(0, m.end()) + first + up.substring(m.end())); // duplicated
        out.add(up.substring(0, m.start()) + up.substring(m.end())); // dropped (never an empty close: comes first)
        out.add(up.substring(0, m.start()) + "<X99/>" + up.substring(m.end())); // unknown id
        out.add(up.substring(0, m.start()) + first.replace(">", "") + up.substring(m.end())); // broken tag
        out.add(up + " <X77/>"); // injected extra marker
        // Crossing spans: move the first span's close to just after the next open.
        Matcher opens = Pattern.compile("<X(\\d+)>").matcher(up);
        if (opens.find()) {
            String id = opens.group(1);
            int secondOpen = opens.find() ? opens.end() : -1;
            String close = "</X" + id + ">";
            int closeAt = up.indexOf(close);
            if (secondOpen > closeAt && closeAt >= 0) {
                String moved = up.substring(0, closeAt) + up.substring(closeAt + close.length(), secondOpen) + close
                        + up.substring(secondOpen);
                out.add(moved);
            }
        }
        return out;
    }
}
