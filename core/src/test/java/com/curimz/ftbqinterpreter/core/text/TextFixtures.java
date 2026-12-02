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
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;

/** Synthetic fixtures ({@code fixtures/ftb-text-fixtures.json}) and fake translators shared by text tests. */
final class TextFixtures {

    /** One fixture: expected segments, or {@code null} when the string must not be translatable. */
    record Fixture(String note, String raw, List<String> segments) {
        @Override
        public String toString() {
            return note;
        }
    }

    static final UnaryOperator<String> IDENTITY = s -> s;
    static final UnaryOperator<String> UPPER = s -> s.toUpperCase(Locale.ROOT);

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
                List<String> segments = null;
                if (o.has("segments")) {
                    segments = new ArrayList<>();
                    for (JsonElement s : o.getAsJsonArray("segments")) {
                        segments.add(s.getAsString());
                    }
                }
                fixtures.add(new Fixture(o.get("note").getAsString(), o.get("raw").getAsString(), segments));
            }
            return fixtures;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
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
}
