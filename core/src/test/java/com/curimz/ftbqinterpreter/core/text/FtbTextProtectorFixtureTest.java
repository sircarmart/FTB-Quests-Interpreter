package com.curimz.ftbqinterpreter.core.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.curimz.ftbqinterpreter.core.text.TextFixtures.Fixture;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Round-trip properties over every committed synthetic fixture. */
class FtbTextProtectorFixtureTest {

    private final TextProtector protector = new FtbTextProtector();

    static Stream<Fixture> fixtures() {
        return TextFixtures.load().stream();
    }

    static Stream<Fixture> translatableFixtures() {
        return fixtures().filter(f -> f.segments() != null);
    }

    @Test
    void fixtureFileCoversManyConstructs() {
        assertTrue(TextFixtures.load().size() >= 50);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtures")
    void classificationAndSegments(Fixture f) {
        ProtectedText p = protector.protect(f.raw());
        assertEquals(f.raw(), p.original());
        if (f.segments() == null) {
            assertFalse(p.isTranslatable(), "should not be translatable");
            assertTrue(p.segments().isEmpty());
        } else {
            assertTrue(p.isTranslatable(), "should be translatable");
            assertEquals(f.segments(), p.segments());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtures")
    void identityTranslationReproducesInputExactly(Fixture f) {
        ProtectedText p = protector.protect(f.raw());
        assertEquals(Optional.of(f.raw()), p.restore(TextFixtures.translateAll(p, TextFixtures.IDENTITY)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtures")
    void upperCasingKeepsEveryProtectedTokenByteIdentical(Fixture f) {
        ProtectedText p = protector.protect(f.raw());
        Optional<String> restored = p.restore(TextFixtures.translateAll(p, TextFixtures.UPPER));
        assertTrue(restored.isPresent(), "upper-cased restore rejected");
        ProtectedText again = protector.protect(restored.get());
        assertEquals(TextFixtures.tokens(p), TextFixtures.tokens(again));
        assertEquals(p.isTranslatable(), again.isTranslatable());
        if (p.isTranslatable()) {
            assertEquals(TextFixtures.translateAll(p, TextFixtures.UPPER), again.segments());
        }
        if (FtbTextProtector.JSON_TEXT_PATTERN.matcher(f.raw()).find() && p.isTranslatable()) {
            JsonParser.parseString(restored.get()); // still valid JSON
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("translatableFixtures")
    void wrongSegmentCountIsRejected(Fixture f) {
        ProtectedText p = protector.protect(f.raw());
        List<String> more = new ArrayList<>(p.segments());
        more.add("extra");
        assertEquals(Optional.empty(), p.restore(more));
        List<String> fewer = new ArrayList<>(p.segments());
        fewer.remove(fewer.size() - 1);
        assertEquals(Optional.empty(), p.restore(fewer));
        assertEquals(Optional.empty(), p.restore(null));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("translatableFixtures")
    void injectedFormattingIsRejected(Fixture f) {
        ProtectedText p = protector.protect(f.raw());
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

    @ParameterizedTest(name = "{0}")
    @MethodSource("translatableFixtures")
    void blankNullAndMultilineTranslationsAreRejected(Fixture f) {
        ProtectedText p = protector.protect(f.raw());
        assertEquals(Optional.empty(), p.restore(tamperFirst(p, s -> "   ")));
        assertEquals(Optional.empty(), p.restore(tamperFirst(p, s -> "")));
        assertEquals(Optional.empty(), p.restore(tamperFirst(p, s -> null)));
        assertEquals(Optional.empty(), p.restore(tamperFirst(p, s -> "X\nY")));
    }

    private static List<String> tamperFirst(ProtectedText p, java.util.function.UnaryOperator<String> f) {
        List<String> out = new ArrayList<>(p.segments());
        out.set(0, f.apply(out.get(0)));
        return out;
    }
}
