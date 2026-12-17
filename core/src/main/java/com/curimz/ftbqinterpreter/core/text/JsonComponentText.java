package com.curimz.ftbqinterpreter.core.text;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * A raw JSON text component (FTB passes strings matching <code>^[&#123;\[]\s*"</code> to Minecraft's strict
 * {@code Component.Serializer}). Only literal text is translatable:
 * <ul>
 *   <li>the string value of a {@code "text"} key of a component object,</li>
 *   <li>bare string elements of the root array and of {@code "extra"} arrays,</li>
 * </ul>
 * recursing only through {@code "extra"}. Everything else ({@code clickEvent}, {@code hoverEvent},
 * {@code translate}/{@code with}, {@code keybind}, {@code score}, {@code selector}, {@code nbt}, styles...)
 * is part of the protected skeleton. Inside a text value, legacy {@code §X} codes, newlines and URLs are
 * protected tokens.
 *
 * <p>The original JSON is scanned with positions by a small strict scanner so that a restore splices new
 * string literals into the exact original bytes: whitespace, key order and escaping of everything else stay
 * byte-identical. A text value whose translation equals its source keeps its original literal.
 */
final class JsonComponentText extends AbstractProtectedText {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    /** A translatable JSON string literal at {@code [start, end)} (quotes included). */
    private record Leaf(int start, int end, String value, RunSequence sequence) {
    }

    private final List<Leaf> leaves;
    private final List<String> segments;
    private final List<String> tokens;

    private JsonComponentText(String original, List<Leaf> leaves) {
        super(original);
        this.leaves = leaves;
        List<String> segs = new ArrayList<>();
        List<String> toks = new ArrayList<>();
        int pos = 0;
        for (Leaf leaf : leaves) {
            toks.add(original.substring(pos, leaf.start()));
            toks.addAll(leaf.sequence().tokens());
            segs.addAll(leaf.sequence().segments());
            pos = leaf.end();
        }
        toks.add(original.substring(pos));
        this.segments = Collections.unmodifiableList(segs);
        this.tokens = Collections.unmodifiableList(toks);
    }

    /** @return the parsed component, or empty when {@code raw} is not strictly valid JSON */
    static Optional<JsonComponentText> parse(String raw) {
        try {
            Scanner scanner = new Scanner(raw);
            scanner.skipWs();
            scanner.value(Context.COMPONENT);
            scanner.skipWs();
            if (scanner.pos != raw.length()) {
                return Optional.empty();
            }
            return Optional.of(new JsonComponentText(raw, List.copyOf(scanner.leaves)));
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            return Optional.empty();
        }
    }

    static RunSequence tokenizeLegacy(String value) {
        RunSequence.Builder b = new RunSequence.Builder();
        int i = 0;
        while (i < value.length()) {
            char c = value.charAt(i);
            if (c == '§') {
                int end = Math.min(value.length(), i + 2);
                b.token(value.substring(i, end));
                i = end;
            } else if (Character.isISOControl(c)) {
                b.token(String.valueOf(c));
                i++;
            } else {
                int url = TextUtil.urlLength(value, i, "§");
                if (url > 0) {
                    b.token(value.substring(i, i + url));
                    i += url;
                } else {
                    b.text(c);
                    i++;
                }
            }
        }
        return b.build();
    }

    @Override
    public List<String> segments() {
        return segments;
    }

    @Override
    List<String> protectedTokens() {
        return tokens;
    }

    @Override
    Optional<String> rebuild(List<String> translatedSegments) {
        String original = original();
        StringBuilder out = new StringBuilder(original.length() + 16);
        int pos = 0;
        int k = 0;
        for (Leaf leaf : leaves) {
            out.append(original, pos, leaf.start());
            Optional<String> value = leaf.sequence().rebuild(translatedSegments, k, JsonComponentText::encode)
                    .map(RunSequence.Rebuilt::raw);
            if (value.isEmpty()) {
                return Optional.empty();
            }
            k += leaf.sequence().segments().size();
            if (value.get().equals(leaf.value())) {
                out.append(original, leaf.start(), leaf.end());
            } else {
                out.append(GSON.toJson(value.get()));
            }
            pos = leaf.end();
        }
        out.append(original, pos, original.length());
        String result = out.toString();
        if (result.equals(original)) {
            return Optional.of(result);
        }
        if (!isStrictJson(result)) {
            return Optional.empty();
        }
        Optional<JsonComponentText> reparsed = parse(result);
        if (reparsed.isEmpty() || !reparsed.get().protectedTokens().equals(tokens)) {
            return Optional.empty();
        }
        return Optional.of(result);
    }

    private static Optional<String> encode(String originalSegment, String translated) {
        String t = TextUtil.strip(translated);
        if (TextUtil.hasControlChar(t) || !TextUtil.noNewOccurrences(originalSegment, t, '§')
                || (t.isEmpty() && !EmptyTranslationPolicy.acceptsEmptyTranslation(originalSegment))) {
            return Optional.empty();
        }
        return Optional.of(t);
    }

    private static boolean isStrictJson(String s) {
        try {
            JsonReader reader = new JsonReader(new StringReader(s));
            reader.setLenient(false);
            // TypeAdapter.read honours the reader's strictness (JsonParser.parseReader would force lenient).
            GSON.getAdapter(JsonElement.class).read(reader);
            return reader.peek() == JsonToken.END_DOCUMENT;
        } catch (JsonParseException | IOException | IllegalStateException e) {
            return false;
        }
    }

    private enum Context {
        /** A text component: string = literal text, object = component, array = list of components. */
        COMPONENT,
        /** The value of a {@code "text"} key: a string here is literal text. */
        TEXT,
        /** Anything else: scanned for validity, never translated. */
        OTHER
    }

    /** Minimal strict JSON (RFC 8259) scanner recording the positions of translatable string literals. */
    private static final class Scanner {
        private final String s;
        private final List<Leaf> leaves = new ArrayList<>();
        private int pos;
        private int depth;

        Scanner(String s) {
            this.s = s;
        }

        void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                    break;
                }
                pos++;
            }
        }

        void value(Context ctx) {
            if (++depth > 512) {
                throw new IllegalArgumentException("too deep");
            }
            char c = s.charAt(pos);
            if (c == '{') {
                object(ctx == Context.COMPONENT);
            } else if (c == '[') {
                array(ctx == Context.COMPONENT ? Context.COMPONENT : Context.OTHER);
            } else if (c == '"') {
                int start = pos;
                String value = string();
                if (ctx == Context.COMPONENT || ctx == Context.TEXT) {
                    leaves.add(new Leaf(start, pos, value, tokenizeLegacy(value)));
                }
            } else if (c == 't') {
                literal("true");
            } else if (c == 'f') {
                literal("false");
            } else if (c == 'n') {
                literal("null");
            } else {
                number();
            }
            depth--;
        }

        private void object(boolean component) {
            pos++;
            skipWs();
            if (s.charAt(pos) == '}') {
                pos++;
                return;
            }
            while (true) {
                skipWs();
                if (s.charAt(pos) != '"') {
                    throw new IllegalArgumentException("expected key");
                }
                String key = string();
                skipWs();
                expect(':');
                skipWs();
                Context child = Context.OTHER;
                if (component && key.equals("text")) {
                    child = Context.TEXT;
                } else if (component && key.equals("extra")) {
                    child = Context.COMPONENT;
                }
                value(child);
                skipWs();
                char c = s.charAt(pos++);
                if (c == '}') {
                    return;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("expected , or }");
                }
            }
        }

        private void array(Context elements) {
            pos++;
            skipWs();
            if (s.charAt(pos) == ']') {
                pos++;
                return;
            }
            while (true) {
                skipWs();
                value(elements);
                skipWs();
                char c = s.charAt(pos++);
                if (c == ']') {
                    return;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("expected , or ]");
                }
            }
        }

        private String string() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (true) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c < 0x20) {
                    throw new IllegalArgumentException("control char in string");
                }
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                char e = s.charAt(pos++);
                switch (e) {
                    case '"', '\\', '/' -> out.append(e);
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        out.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                        pos += 4;
                    }
                    default -> throw new IllegalArgumentException("bad escape");
                }
            }
        }

        private void number() {
            int start = pos;
            if (s.charAt(pos) == '-') {
                pos++;
            }
            digits();
            if (pos < s.length() && s.charAt(pos) == '.') {
                pos++;
                digits();
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                    pos++;
                }
                digits();
            }
            if (pos == start) {
                throw new IllegalArgumentException("unexpected char");
            }
        }

        private void digits() {
            int start = pos;
            while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                pos++;
            }
            if (pos == start) {
                throw new IllegalArgumentException("expected digit");
            }
        }

        private void literal(String word) {
            if (!s.startsWith(word, pos)) {
                throw new IllegalArgumentException("unexpected literal");
            }
            pos += word.length();
        }

        private void expect(char c) {
            if (s.charAt(pos++) != c) {
                throw new IllegalArgumentException("expected " + c);
            }
        }
    }
}
