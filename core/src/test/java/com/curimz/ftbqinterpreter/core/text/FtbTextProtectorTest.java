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

    /** Restores the default (sentence-level when there are inline tokens) form. */
    private Optional<String> translate(String raw, String... translations) {
        ProtectedText p = protector.protect(raw);
        return p.restore(List.of(translations));
    }

    /** Restores the per-run form (the fallback of a sentence-level form). */
    private Optional<String> translatePerRun(String raw, String... translations) {
        ProtectedText p = TextFixtures.perRun(protector.protect(raw));
        return p.restore(List.of(translations));
    }

    @Test
    void formatCodesStayInPlace() {
        assertEquals(Optional.of("&6Manzanas&r doradas son &lricas&r."),
                translatePerRun("&6Golden&r apples are &ltasty&r.", "Manzanas", "doradas son", "ricas"));
        assertEquals(List.of("<x1>Golden apples</x1> are <x2>tasty</x2>."),
                protector.protect("&6Golden apples&r are &ltasty&r.").segments());
        assertEquals(Optional.of("Las &6manzanas doradas&r son &lricas&r."), translate(
                "&6Golden apples&r are &ltasty&r.", "Las <x1>manzanas doradas</x1> son <x2>ricas</x2>."));
    }

    @Test
    void emptyTranslationForShortWordIsAcceptedPerRun() {
        Optional<String> restored = translatePerRun("The &bKettle&r must be placed.",
                "", "Чайник", "нужно поставить.");
        assertEquals(Optional.of(" &bЧайник&r нужно поставить."), restored);
        assertTrue(restored.orElseThrow().contains("&bЧайник&r"));
        // A short word may vanish only while other text remains; a string that would end up empty is rejected.
        assertEquals(Optional.empty(), translatePerRun(" The ", ""));
        assertEquals(Optional.empty(), translatePerRun("The", ""));
        assertEquals(Optional.empty(), translatePerRun("&bThe&r", ""));
        assertEquals(Optional.empty(), translatePerRun("The &bTea&r", "", ""));
    }

    @Test
    void emptyTranslationForLongSegmentIsStillRejectedPerRun() {
        assertEquals(Optional.empty(), translatePerRun("The &bKettle&r must be placed.",
                "", "Чайник большой", ""));
        assertEquals(Optional.empty(), translatePerRun("Kettle", ""));
    }

    @Test
    void emptyJsonTextValueIsRejected() {
        // Each JSON text value is checked on its own, so a value that would become empty is rejected.
        assertEquals(Optional.empty(), translate("[\"The \",\"Kettle\"]", "", "Чайник"));
        assertEquals(Optional.of("{\"text\":\"Чайник\"}"), translate("{\"text\":\"The Kettle\"}", "Чайник"));
        assertEquals(Optional.empty(), translate("{\"text\":\"The\"}", ""));
        assertEquals(Optional.empty(), translate("{\"text\":\"Kettle\"}", ""));
    }

    @Test
    void markersMayBeReorderedAndKeepTheirTokens() {
        String raw = "Craft a &6Witch's Cauldron&r with &b&lgold&r to begin.";
        assertEquals(List.of("Craft a <x1>Witch's Cauldron</x1> with <x2>gold</x2> to begin."),
                protector.protect(raw).segments());
        assertEquals(Optional.of("&b&l金&rで&6魔女の大釜&rを作る。"),
                translate(raw, "<x2>金</x2>で<x1>魔女の大釜</x1>を作る。"));
        // Nested spans are fine; case changes and spaces inside a tag are tolerated.
        assertEquals(Optional.of("Mit &6Gold &b&lund&r Hexenkessel&r beginnen."),
                translate(raw, "Mit <X1>Gold <x2>und</x2> Hexenkessel</ x1 > beginnen."));
    }

    @Test
    void translatorSpacingAroundMarkersIsNormalised() {
        String raw = "Craft a &6Witch's Cauldron&r to begin";
        String expected = "Crea un &6caldero de bruja&r para empezar";
        assertEquals(Optional.of(expected), translate(raw, "Crea un <x1>caldero de bruja</x1> para empezar"));
        assertEquals(Optional.of(expected), translate(raw, "Crea un  <x1> caldero de bruja </x1>  para empezar"));
        assertEquals(Optional.of(expected), translate(raw, "Crea un<x1> caldero de bruja </x1>para empezar"));
        // Glued words get their space back...
        assertEquals(Optional.of(expected), translate(raw, "Crea un<x1>caldero de bruja</x1>para empezar"));
        // ...but not in scripts written without spaces.
        assertEquals(Optional.of("魔女の&6大釜&rを作る"),
                translate(raw, "魔女の<x1>大釜</x1>を作る"));
        // Around a visible token (URL) each side keeps the source's spacing.
        assertEquals(Optional.of("Lee https://example.com/guide antes de crear la &bmesa&r."),
                translate("Read https://example.com/guide before crafting the &bAlchemy Table&r.",
                        "Lee<x1/>antes de crear la <x2>mesa</x2>."));
    }

    @Test
    void damagedMarkersAreRejected() {
        String raw = "Craft a &6Witch's Cauldron&r with &bgold&r to begin.";
        ProtectedText p = protector.protect(raw);
        assertEquals(List.of("Craft a <x1>Witch's Cauldron</x1> with <x2>gold</x2> to begin."), p.segments());
        for (String damaged : List.of(
                "Crea un caldero de bruja</x1> con <x2>oro</x2>.", // missing open
                "Crea un <x1>caldero de bruja con <x2>oro</x2>.", // missing close (not an empty one)
                "Crea un <x1>caldero</x1> de <x1>bruja</x1> con <x2>oro</x2>.", // duplicated
                "Crea un <x1>caldero de bruja</x1> con <x2>oro</x2> <x3/>.", // unknown
                "Crea un <x1>caldero de <x2>bruja</x1> con oro</x2>.", // crossing spans
                "Crea un </x1>caldero de bruja<x1> con <x2>oro</x2>.", // close before open
                "Crea un <x1/>caldero de bruja</x1> con <x2>oro</x2>.", // wrong kind
                "Crea un <x1>caldero de bruja</x1 con <x2>oro</x2>.", // broken tag
                "Crea un <x1>caldero de bruja</x1> con <x2>oro</x2> & más.")) { // injected '&'
            assertEquals(Optional.empty(), p.restore(List.of(damaged)), damaged);
        }
        // Synthetic closes are required too.
        assertEquals(Optional.empty(), translate("&aGreen &bblue", "<x1>Verde <x2>azul</x2>"));
        assertEquals(Optional.empty(), translate("&aGreen &bblue", "<x1>Verde </x1><x2>azul"));
    }

    @Test
    void rejectsImplausibleLetterCountsWithoutCountingMarkersOrOpaqueTokens() {
        assertEquals(Optional.empty(), translate("Get to know the mods", "Hi"));
        assertEquals(Optional.empty(), translate("Get to know the mods", "long".repeat(20)));
        assertEquals(Optional.empty(), translate("Read &6the instructions&r at {key:example}",
                "<x1>Va</x1><x2/>"));
    }

    @Test
    void normalizesProviderNonBreakingSpaces() {
        assertEquals(Optional.of("Bonjour mon ami !"),
                translate("Hello my friend!", "Bonjour\u00a0mon\u2007ami\u202f!"));
        assertEquals(Optional.of("Voici &6mon ami&r !"),
                translate("This is &6my friend&r !", "Voici <x1>mon\u202fami</x1>\u00a0!"));
    }

    @Test
    void bracketMarkersAreAnExplicitAlternative() {
        ProtectedText p = new FtbTextProtector(MarkerStyle.BRACKET).protect("Find the &6golden key&r.");
        assertEquals(List.of("Find the [1]golden key[2]."), p.segments());
        assertEquals(Optional.of("Encuentra la &6llave dorada&r."),
                p.restore(List.of("Encuentra la [1]llave dorada[2].")));
        assertEquals(Optional.empty(), p.restore(List.of("Encuentra la [1]llave dorada[2]. [oops]")));
    }

    @Test
    void sentenceFormFallsBackToPerRun() {
        ProtectedText p = protector.protect("Craft a &6Cauldron&r now");
        ProtectedText perRun = p.fallback().orElseThrow();
        assertEquals(List.of("Craft a", "Cauldron", "now"), perRun.segments());
        assertTrue(perRun.fallback().isEmpty());
        assertEquals(Optional.of("Crea un &6Caldero&r ya"), perRun.restore(List.of("Crea un", "Caldero", "ya")));
        // No inline tokens: no sentence form, no fallback.
        assertTrue(protector.protect("&6Just a title&r").fallback().isEmpty());
        assertTrue(protector.protect("Plain words only").fallback().isEmpty());
        // Text that could be mistaken for a marker: per-run only.
        ProtectedText lookalike = protector.protect("Use <x1> tags &6here&r now");
        assertTrue(lookalike.fallback().isEmpty());
        assertEquals(List.of("Use <x1> tags", "here", "now"), lookalike.segments());
    }

    @Test
    void surroundingWhitespaceIsPreservedAndTranslatorWhitespaceTrimmed() {
        assertEquals(Optional.of("   Hola mundo   "), translate("   Hello world   ", "Hola mundo"));
        assertEquals(Optional.empty(), translate("   Hello world   ", "  Hola mundo \t"));
        assertEquals(Optional.of("&aVerde &bazul"), translatePerRun("&aGreen &bblue", "Verde", "azul"));
        assertEquals(Optional.of("&aVerde &bazul"), translate("&aGreen &bblue", " <x1>Verde</x1> <x2>azul</x2>  "));
    }

    @Test
    void literalAmpersandAndBracesAreReEscaped() {
        assertEquals(Optional.of("Agricultura \\& Jardiner\u00eda"),
                translate("Farming \\& Gardening", "Agricultura & Jardiner\u00eda"));
        assertEquals(Optional.of("Usa llaves \\{rizadas\\} &7con cuidado"),
                translatePerRun("Use \\{curly\\} braces &7carefully", "Usa llaves {rizadas}", "con cuidado"));
        assertEquals(Optional.of("Usa llaves \\{rizadas\\} &7con cuidado"),
                translate("Use \\{curly\\} braces &7carefully", "Usa llaves {rizadas} <x1>con cuidado</x1>"));
        // The translator may drop the ampersand.
        assertEquals(Optional.of("&eConsejos y trucos&r para principiantes"),
                translatePerRun("&eTips \\& Tricks&r for beginners", "Consejos y trucos", "para principiantes"));
        assertEquals(Optional.of("&eConsejos \\& trucos&r para principiantes"),
                translate("&eTips \\& Tricks&r for beginners", "<x1>Consejos & trucos</x1> para principiantes"));
    }

    @Test
    void newlineSequencesAndComponentsAreKept() {
        assertEquals(Optional.of("Primera\\nSegunda"), translate("First\\nSecond", "Primera", "Segunda"));
        assertEquals(Optional.of("Pulsa {key.jump} para saltar"),
                translatePerRun("Press {key.jump} to jump", "Pulsa", "para saltar"));
        assertEquals(Optional.of("Pulsa {key.jump} para saltar"),
                translate("Press {key.jump} to jump", "Pulsa <x1/> para saltar"));
        assertEquals(Optional.of("Haz clic {open_url:https://example.com text:here} para leer"),
                translate("Click {open_url:https://example.com text:here} to read", "Haz clic <x1/> para leer"));
        // One sentence segment per line.
        assertEquals(List.of("Craft a <x1>Cauldron</x1>.", "Then <x1>brew</x1>."),
                protector.protect("Craft a &6Cauldron&r.\\nThen &bbrew&r.").segments());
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
                translatePerRun("&aOdd \\escape here&r and more", "Odd escape here", "y m\u00e1s"));
        // In the sentence form an unchanged segment keeps its bytes too.
        assertEquals(Optional.of("&aOdd \\escape here&r and more"),
                translate("&aOdd \\escape here&r and more", "<x1>Odd escape here</x1> and more"));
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

    /**
     * Fuzz: random mixes of every construct must round-trip with identity and keep tokens when upper-cased, in both
     * the default and the per-run form; sentence forms must also survive reordered markers or reject them.
     */
    @Test
    void randomStringsRoundTrip() {
        String[] atoms = {
            "Hello", " ", "world", "  ", "&a", "&L", "&r", "\u00a7b", "&#00FF00", "&#12", "\\&", "\\{", "\\}", "\\",
            "\\n", "\n", "\t", "{key.jump}", "{@pagebreak}", "{image:a:b.png width:1}", "{open_url:http://x.y text:z}",
            "{", "}", "&", "& ", "42", ".", "\u00e9t\u00e9", "\u65e5\u672c", "\ud83c\udf89", "https://ex.com/p?q=1",
            "\"", "'", "\u00a0", "ß", "<x1>", "</x2>", "<", ">"
        };
        Random random = new Random(1234);
        int translatable = 0;
        int upperRejected = 0;
        int sentences = 0;
        int reversedRejected = 0;
        for (int n = 0; n < 20_000; n++) {
            StringBuilder sb = new StringBuilder();
            int len = 1 + random.nextInt(8);
            for (int i = 0; i < len; i++) {
                sb.append(atoms[random.nextInt(atoms.length)]);
            }
            String raw = sb.toString();
            ProtectedText p = protector.protect(raw);
            List<ProtectedText> forms = new ArrayList<>(List.of(p));
            p.fallback().ifPresent(forms::add);
            for (ProtectedText form : forms) {
                assertEquals(Optional.of(raw), form.restore(TextFixtures.translateAll(form, TextFixtures.IDENTITY)),
                        raw);
            }
            if (!p.isTranslatable()) {
                continue;
            }
            translatable++;
            List<String> upperRuns = TextFixtures.translateAll(TextFixtures.perRun(p), TextFixtures.UPPER);
            for (ProtectedText form : forms) {
                Optional<String> restored = form.restore(TextFixtures.translateAll(form, TextFixtures.UPPER));
                if (restored.isPresent()) {
                    ProtectedText again = protector.protect(restored.get());
                    assertEquals(TextFixtures.tokens(p), TextFixtures.tokens(again), raw);
                    assertEquals(upperRuns.stream().map(TextUtil::normalizeSpaces).toList(),
                            TextFixtures.perRun(again).segments().stream().map(TextUtil::normalizeSpaces).toList(), raw);
                } else {
                    // Only legitimate when upper-casing changes how adjacent text binds (e.g. text glued to a URL
                    // token, where "\https" kept the original from being a URL). Must stay rare.
                    upperRejected++;
                }
                List<String> tampered = new ArrayList<>(form.segments());
                tampered.set(0, "&c" + tampered.get(0));
                assertEquals(Optional.empty(), form.restore(tampered), raw);
            }
            if (p.fallback().isPresent()) {
                sentences++;
                Optional<String> reversed = p.restore(TextFixtures.translateAll(p, TextFixtures.REVERSED));
                if (reversed.isPresent()) {
                    assertEquals(TextFixtures.sorted(TextFixtures.tokens(p)),
                            TextFixtures.sorted(TextFixtures.tokens(protector.protect(reversed.get()))), raw);
                } else {
                    reversedRejected++; // e.g. a moved "\" now escaping a code: the per-run fallback handles it
                }
            }
        }
        assertTrue(translatable > 5_000, "fuzz produced too few translatable strings: " + translatable);
        assertTrue(upperRejected * 200 < translatable, "too many upper-case rejections: " + upperRejected);
        assertTrue(sentences > 200, "fuzz produced too few sentence forms: " + sentences);
        assertTrue(reversedRejected * 20 < sentences, "too many reordering rejections: " + reversedRejected);
    }
}
