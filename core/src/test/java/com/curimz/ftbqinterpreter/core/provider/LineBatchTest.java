package com.curimz.ftbqinterpreter.core.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.curimz.ftbqinterpreter.core.provider.TranslationException.Kind;
import java.util.List;
import org.junit.jupiter.api.Test;

class LineBatchTest {

    @Test
    void joinsNonBlankLinesAndRestoresWhitespace() throws Exception {
        LineBatch b = LineBatch.of(List.of("  Hello ", "", "World", "   "));
        assertEquals("Hello\nWorld", b.joined());
        assertEquals(List.of("  Hola ", "", "Mundo", "   "), b.split("Hola  \n Mundo"));
    }

    @Test
    void multiLineTextIsSentAsSeveralLinesAndRejoined() throws Exception {
        LineBatch b = LineBatch.of(List.of("a\n\nb", "c"));
        assertEquals("a\nb\nc", b.joined());
        assertEquals(3, b.lineCount());
        assertEquals(List.of("A\n\nB", "C"), b.split("A\nB\nC"));
    }

    @Test
    void toleratesTrailingNewlineAndCrLf() throws Exception {
        LineBatch b = LineBatch.of(List.of("a", "b"));
        assertEquals(List.of("A", "B"), b.split("A\r\nB\n"));
    }

    @Test
    void countMismatchIsBadResponse() {
        LineBatch b = LineBatch.of(List.of("a", "b", "c"));
        TranslationException e = assertThrows(TranslationException.class, () -> b.split("A B\nC"));
        assertEquals(Kind.BAD_RESPONSE, e.kind());
    }

    @Test
    void emptyTranslatedLineIsBadResponse() {
        LineBatch b = LineBatch.of(List.of("Hello", "world"));
        assertEquals(Kind.BAD_RESPONSE,
                assertThrows(TranslationException.class, () -> b.split("Hola\n ")).kind());
    }

    @Test
    void emptyTranslationForShortWordIsAccepted() throws Exception {
        assertEquals(List.of(""), LineBatch.of(List.of("The")).split(""));
        assertEquals(List.of("  "), LineBatch.of(List.of(" The ")).split(" "));
        assertEquals(List.of(""), LineBatch.of(List.of("Les")).fromLines(List.of("")));
    }

    @Test
    void emptyTranslationForMultiWordSourceIsRejected() {
        LineBatch b = LineBatch.of(List.of("Iron Grate"));
        assertEquals(Kind.BAD_RESPONSE,
                assertThrows(TranslationException.class, () -> b.split("")).kind());
    }

    @Test
    void batchAcceptsArticleLineAndNormalLine() throws Exception {
        LineBatch b = LineBatch.of(List.of("The", "Kettle"));
        assertEquals("The\nKettle", b.joined());
        assertEquals(List.of("", "Чайник"), b.split("\nЧайник"));
    }

    @Test
    void allBlankIsEmpty() {
        assertTrue(LineBatch.of(List.of(" ", "")).isEmpty());
    }
}
