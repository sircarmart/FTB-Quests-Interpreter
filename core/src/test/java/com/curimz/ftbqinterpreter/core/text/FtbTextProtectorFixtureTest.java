package com.curimz.ftbqinterpreter.core.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.curimz.ftbqinterpreter.core.text.TextFixtures.Fixture;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Round-trip properties over every committed synthetic fixture, for both protected forms: the default
 * (sentence-level when the string has inline tokens) and its per-run {@link ProtectedText#fallback()}.
 */
class FtbTextProtectorFixtureTest {

    private final TextProtector protector = new FtbTextProtector();

    static Stream<Fixture> fixtures() {
        return TextFixtures.load().stream();
    }

    static Stream<Fixture> translatableFixtures() {
        return fixtures().filter(f -> f.segments() != null);
    }

    /** Fixtures with a sentence-level form (inline tokens). */
    static Stream<Fixture> sentenceFixtures() {
        return translatableFixtures().filter(f -> !f.joined().equals(f.segments()));
    }

    /** Both forms of a fixture: the default one and, if any, its per-run fallback. */
    private List<ProtectedText> forms(Fixture f) {
        ProtectedText p = protector.protect(f.raw());
        List<ProtectedText> forms = new ArrayList<>();
        forms.add(p);
        p.fallback().ifPresent(forms::add);
        return forms;
    }

    @Test
    void fixtureFileCoversManyConstructs() {
        assertTrue(TextFixtures.load().size() >= 50);
        assertTrue(sentenceFixtures().count() >= 10);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtures")
    void classificationAndSegments(Fixture f) {
        ProtectedText p = protector.protect(f.raw());
        assertEquals(f.raw(), p.original());
        if (f.segments() == null) {
            assertFalse(p.isTranslatable(), "should not be translatable");
            assertTrue(p.segments().isEmpty());
            assertTrue(p.fallback().isEmpty());
        } else {
            assertTrue(p.isTranslatable(), "should be translatable");
            assertEquals(f.joined(), p.segments(), "sentence-level segments");
            assertEquals(f.segments(), TextFixtures.perRun(p).segments(), "per-run segments");
            assertEquals(!f.joined().equals(f.segments()), p.fallback().isPresent(), "has a per-run fallback");
            p.fallback().ifPresent(fb -> {
                assertEquals(f.raw(), fb.original());
                assertTrue(fb.fallback().isEmpty(), "the per-run form is the last resort");
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtures")
    void identityTranslationReproducesInputExactly(Fixture f) {
        for (ProtectedText p : forms(f)) {
            assertEquals(Optional.of(f.raw()), p.restore(TextFixtures.translateAll(p, TextFixtures.IDENTITY)));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtures")
    void upperCasingKeepsEveryProtectedTokenByteIdentical(Fixture f) {
        ProtectedText p = protector.protect(f.raw());
        List<String> upperRuns = TextFixtures.translateAll(TextFixtures.perRun(p), TextFixtures.UPPER);
        for (ProtectedText form : forms(f)) {
            Optional<String> restored = form.restore(TextFixtures.translateAll(form, TextFixtures.UPPER));
            assertTrue(restored.isPresent(), "upper-cased restore rejected");
            ProtectedText again = protector.protect(restored.get());
            assertEquals(TextFixtures.tokens(p), TextFixtures.tokens(again));
            assertEquals(p.isTranslatable(), again.isTranslatable());
            if (p.isTranslatable()) {
                assertEquals(upperRuns, TextFixtures.perRun(again).segments());
            }
            if (FtbTextProtector.JSON_TEXT_PATTERN.matcher(f.raw()).find() && p.isTranslatable()) {
                JsonParser.parseString(restored.get()); // still valid JSON
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("translatableFixtures")
    void wrongSegmentCountIsRejected(Fixture f) {
        for (ProtectedText p : forms(f)) {
            List<String> more = new ArrayList<>(p.segments());
            more.add("extra");
            assertEquals(Optional.empty(), p.restore(more));
            List<String> fewer = new ArrayList<>(p.segments());
            fewer.remove(fewer.size() - 1);
            assertEquals(Optional.empty(), p.restore(fewer));
            assertEquals(Optional.empty(), p.restore(null));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("translatableFixtures")
    void injectedFormattingIsRejected(Fixture f) {
        for (ProtectedText p : forms(f)) {
            for (String injection : List.of("§c", "§")) {
                assertEquals(Optional.empty(), p.restore(tamperFirst(p, s -> injection + s)), injection);
            }
            if (!FtbTextProtector.JSON_TEXT_PATTERN.matcher(f.raw()).find()) {
                // In FTB text '&', '{', '}' and '\' are syntax; inside JSON text values they are literal.
                for (String injection : List.of("&c", "&#FF0000", "{", "}", "{@pagebreak}", "{image:x:y.png}", "\\")) {
                    assertEquals(Optional.empty(), p.restore(tamperFirst(p, s -> injection + s)), injection);
                    assertEquals(Optional.empty(), p.restore(tamperFirst(p, s -> s + injection)), injection);
                }
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("translatableFixtures")
    void blankNullAndMultilineTranslationsAreRejected(Fixture f) {
        for (ProtectedText p : forms(f)) {
            if (EmptyTranslationPolicy.acceptsEmptyTranslation(p.segments().get(0))) {
                assertTrue(p.restore(tamperFirst(p, s -> "   ")).isPresent());
                assertTrue(p.restore(tamperFirst(p, s -> "")).isPresent());
            } else {
                assertEquals(Optional.empty(), p.restore(tamperFirst(p, s -> "   ")));
                assertEquals(Optional.empty(), p.restore(tamperFirst(p, s -> "")));
            }
            assertEquals(Optional.empty(), p.restore(tamperFirst(p, s -> null)));
            assertEquals(Optional.empty(), p.restore(tamperFirst(p, s -> "X\nY")));
        }
    }

    // ------------------------------------------------------------------------------------ sentence form only

    @ParameterizedTest(name = "{0}")
    @MethodSource("sentenceFixtures")
    void reorderedMarkersRestoreWithEveryTokenByteIdentical(Fixture f) {
        ProtectedText p = protector.protect(f.raw());
        Optional<String> restored = p.restore(TextFixtures.translateAll(p, TextFixtures.REVERSED));
        assertTrue(restored.isPresent(), () -> "reordered restore rejected: "
                + TextFixtures.translateAll(p, TextFixtures.REVERSED));
        ProtectedText again = protector.protect(restored.get());
        assertEquals(TextFixtures.sorted(TextFixtures.tokens(p)), TextFixtures.sorted(TextFixtures.tokens(again)));
        assertEquals(letters(upperDisplay(f.raw())), letters(display(restored.get())), "no text lost or duplicated");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("sentenceFixtures")
    void spacesAddedOrRemovedAroundMarkersAreNormalised(Fixture f) {
        ProtectedText p = protector.protect(f.raw());
        String expected = p.restore(TextFixtures.translateAll(p, TextFixtures.UPPER)).orElseThrow();
        for (UnaryOperator<String> noisy : List.of(TextFixtures.SPACEY, TextFixtures.GLUED)) {
            Optional<String> restored = p.restore(TextFixtures.translateAll(p, noisy));
            assertTrue(restored.isPresent(), () -> "rejected: " + TextFixtures.translateAll(p, noisy));
            assertEquals(TextFixtures.tokens(p), TextFixtures.tokens(protector.protect(restored.get())));
            assertEquals(display(expected), display(restored.get()),
                    () -> "translated " + TextFixtures.translateAll(p, noisy));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("sentenceFixtures")
    void damagedMarkersAreRejectedAndThePerRunFallbackStillWorks(Fixture f) {
        ProtectedText p = protector.protect(f.raw());
        List<String> corruptions = TextFixtures.corruptions(p.segments().get(0));
        assertFalse(corruptions.isEmpty());
        for (String damaged : corruptions) {
            List<String> translated = TextFixtures.translateAll(p, TextFixtures.UPPER);
            translated.set(0, damaged);
            assertEquals(Optional.empty(), p.restore(translated), damaged);
        }
        ProtectedText fallback = p.fallback().orElseThrow();
        Optional<String> restored = fallback.restore(TextFixtures.translateAll(fallback, TextFixtures.UPPER));
        assertTrue(restored.isPresent());
        assertEquals(TextFixtures.tokens(p), TextFixtures.tokens(protector.protect(restored.get())));
    }

    // ------------------------------------------------------------------------------------------- helpers

    /** What FTB displays (text runs only), for plain formatted strings. */
    static String display(String raw) {
        return String.join("", FormattedText.parse(raw).sequence().runDisplays());
    }

    private static String upperDisplay(String raw) {
        return display(raw).toUpperCase(java.util.Locale.ROOT);
    }

    /** The multiset of non-whitespace characters, as a sorted string. */
    private static String letters(String s) {
        return s.codePoints().filter(c -> !Character.isWhitespace(c)).sorted()
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }

    private static List<String> tamperFirst(ProtectedText p, java.util.function.UnaryOperator<String> f) {
        List<String> out = new ArrayList<>(p.segments());
        out.set(0, f.apply(out.get(0)));
        return out;
    }
}
