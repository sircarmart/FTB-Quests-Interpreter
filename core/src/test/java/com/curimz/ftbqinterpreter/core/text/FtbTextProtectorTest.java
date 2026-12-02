package com.curimz.ftbqinterpreter.core.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Behaviour of concrete translations (not just identity / upper-casing). */
class FtbTextProtectorTest {

    private final TextProtector protector = new FtbTextProtector();

    private Optional<String> translate(String raw, String... translations) {
        ProtectedText p = protector.protect(raw);
        return p.restore(List.of(translations));
    }

    @Test
    void formatCodesStayInPlace() {
        assertEquals(Optional.of("&6Manzanas&r doradas son &lricas&r."),
                translate("&6Golden&r apples are &ltasty&r.", "Manzanas", "doradas son", "ricas"));
    }

    @Test
    void surroundingWhitespaceIsPreservedAndTranslatorWhitespaceTrimmed() {
        assertEquals(Optional.of("   Hola mundo   "), translate("   Hello world   ", "Hola mundo"));
        assertEquals(Optional.of("   Hola mundo   "), translate("   Hello world   ", "  Hola mundo \t"));
        assertEquals(Optional.of("&aVerde &bazul"), translate("&aGreen &bblue", "Verde", "azul"));
    }

    @Test
    void literalAmpersandAndBracesAreReEscaped() {
        assertEquals(Optional.of("Agricultura \\& Jardiner\u00eda"),
                translate("Farming \\& Gardening", "Agricultura & Jardiner\u00eda"));
        assertEquals(Optional.of("Usa llaves \\{rizadas\\} &7con cuidado"),
                translate("Use \\{curly\\} braces &7carefully", "Usa llaves {rizadas}", "con cuidado"));
        // The translator may drop the ampersand.
        assertEquals(Optional.of("&eConsejos y trucos&r para principiantes"),
                translate("&eTips \\& Tricks&r for beginners", "Consejos y trucos", "para principiantes"));
    }

    @Test
    void newlineSequencesAndComponentsAreKept() {
        assertEquals(Optional.of("Primera\\nSegunda"), translate("First\\nSecond", "Primera", "Segunda"));
        assertEquals(Optional.of("Pulsa {key.jump} para saltar"),
                translate("Press {key.jump} to jump", "Pulsa", "para saltar"));
        assertEquals(Optional.of("Haz clic {open_url:https://example.com text:here} para leer"),
                translate("Click {open_url:https://example.com text:here} to read", "Haz clic", "para leer"));
    }

    @Test
    void urlsAreProtected() {
        ProtectedText p = protector.protect("See https://example.com/a_b?c=d.");
        assertEquals(List.of("See"), p.segments());
        assertEquals(Optional.of("Mira https://example.com/a_b?c=d."), p.restore(List.of("Mira")));
    }

    @Test
    void unchangedSegmentsKeepTheirOriginalBytes() {
        // "\escape" displays as "escape"; an unchanged segment must not lose the original backslash.
        assertEquals(Optional.of("&aOdd \\escape here&r y m\u00e1s"),
                translate("&aOdd \\escape here&r and more", "Odd escape here", "y m\u00e1s"));
    }

    @Test
    void literalModeStringsStayLiteral() {
        // No '&', '§' or '{' → FTB keeps backslashes literally; translation must not switch modes.
        assertEquals(Optional.of("Ruta C:\\Juegos"), translate("Path C:\\Games", "Ruta C:\\Juegos"));
        assertEquals(Optional.empty(), translate("Salt and pepper", "Sal & pimienta"));
        assertEquals(Optional.empty(), translate("Path C:\\Games", "Ruta C:\\nuevo"));
    }

    @Test
    void escapeModeRejectsNewBackslashes() {
        assertEquals(Optional.empty(), translate("&aHello", "Hola\\"));
        assertEquals(Optional.empty(), translate("&aHello", "Ho\\la"));
    }

    @Test
    void escapeModeKeepsExistingLiteralBackslash() {
        // "\\\\" in escape mode displays one backslash; it is re-encoded when it survives translation.
        ProtectedText p = protector.protect("&aUse a \\\\ slash");
        assertEquals(List.of("Use a \\ slash"), p.segments());
        assertEquals(Optional.of("&aUsa una \\\\ barra"), p.restore(List.of("Usa una \\ barra")));
        // A literal backslash before '&' already escapes it: "\\&" displays "\&".
        ProtectedText q = protector.protect("&aA\\\\& B");
        assertEquals(List.of("A\\& B"), q.segments());
        assertEquals(Optional.of("&aX\\\\& Y"), q.restore(List.of("X\\& Y")));
    }

    @Test
    void injectedCodesAreRejected() {
        assertEquals(Optional.empty(), translate("&aHello", "&cHola"));
        assertEquals(Optional.empty(), translate("&aHello", "\u00a7cHola"));
        assertEquals(Optional.empty(), translate("&aHello", "Hola {x}"));
        assertEquals(Optional.empty(), translate("Farming \\& Gardening", "A & B & C"));
    }

    @Test
    void jsonOnlyTextValuesChangeAndLayoutIsKept() {
        String raw = "{ \"text\" : \"Hello \", \"color\":\"gold\", \"extra\":[{\"text\":\"world\","
                + "\"clickEvent\":{\"action\":\"open_url\",\"value\":\"https://example.com\"}}, \"!\"] }";
        ProtectedText p = protector.protect(raw);
        assertEquals(List.of("Hello", "world"), p.segments());
        String expected = "{ \"text\" : \"Hola \", \"color\":\"gold\", \"extra\":[{\"text\":\"mundo\","
                + "\"clickEvent\":{\"action\":\"open_url\",\"value\":\"https://example.com\"}}, \"!\"] }";
        assertEquals(Optional.of(expected), p.restore(List.of("Hola", "mundo")));
    }

    @Test
    void jsonTextValuesAreEscapedAndMayContainFtbSyntaxCharacters() {
        ProtectedText p = protector.protect("{\"text\":\"Say hi\"}");
        assertEquals(Optional.of("{\"text\":\"Di \\\"hola\\\" & {adi\u00f3s} \\\\o/\"}"),
                p.restore(List.of("Di \"hola\" & {adi\u00f3s} \\o/")));
    }

    @Test
    void jsonSectionCodesAreProtected() {
        ProtectedText p = protector.protect("{\"text\":\"\u00a76Gold \u00a7rnormal\"}");
        assertEquals(Optional.of("{\"text\":\"\u00a76Oro \u00a7rnormal\"}"), p.restore(List.of("Oro", "normal")));
        assertEquals(Optional.empty(), p.restore(List.of("\u00a7cOro", "normal")));
    }

    @Test
    void untranslatableStringsRestoreOnlyFromEmptyList() {
        ProtectedText p = protector.protect("{@pagebreak}");
        assertFalse(p.isTranslatable());
        assertEquals(Optional.of("{@pagebreak}"), p.restore(List.of()));
        assertEquals(Optional.empty(), p.restore(List.of("x")));
    }

    @Test
    void nullIsRejected() {
        assertThrows(NullPointerException.class, () -> protector.protect(null));
    }

    /** Fuzz: random mixes of every construct must round-trip with identity and keep tokens when upper-cased. */
    @Test
    void randomStringsRoundTrip() {
        String[] atoms = {
            "Hello", " ", "world", "  ", "&a", "&L", "&r", "\u00a7b", "&#00FF00", "&#12", "\\&", "\\{", "\\}", "\\",
            "\\n", "\n", "\t", "{key.jump}", "{@pagebreak}", "{image:a:b.png width:1}", "{open_url:http://x.y text:z}",
            "{", "}", "&", "& ", "42", ".", "\u00e9t\u00e9", "\u65e5\u672c", "\ud83c\udf89", "https://ex.com/p?q=1",
            "\"", "'", "\u00a0", "ß"
        };
        Random random = new Random(1234);
        int translatable = 0;
        int upperRejected = 0;
        for (int n = 0; n < 20_000; n++) {
            StringBuilder sb = new StringBuilder();
            int len = 1 + random.nextInt(8);
            for (int i = 0; i < len; i++) {
                sb.append(atoms[random.nextInt(atoms.length)]);
            }
            String raw = sb.toString();
            ProtectedText p = protector.protect(raw);
            assertEquals(Optional.of(raw), p.restore(TextFixtures.translateAll(p, TextFixtures.IDENTITY)), raw);
            if (!p.isTranslatable()) {
                continue;
            }
            translatable++;
            List<String> upper = TextFixtures.translateAll(p, TextFixtures.UPPER);
            Optional<String> restored = p.restore(upper);
            if (restored.isPresent()) {
                ProtectedText again = protector.protect(restored.get());
                assertEquals(TextFixtures.tokens(p), TextFixtures.tokens(again), raw);
                assertEquals(upper, again.segments(), raw);
            } else {
                // Only legitimate when upper-casing changes how adjacent text binds (e.g. text glued to a URL
                // token, where "\https" kept the original from being a URL). Must stay rare.
                upperRejected++;
            }

            List<String> tampered = new ArrayList<>(p.segments());
            tampered.set(0, "&c" + tampered.get(0));
            assertEquals(Optional.empty(), p.restore(tampered), raw);
        }
        assertTrue(translatable > 5_000, "fuzz produced too few translatable strings: " + translatable);
        assertTrue(upperRejected * 200 < translatable, "too many upper-case rejections: " + upperRejected);
    }
}
