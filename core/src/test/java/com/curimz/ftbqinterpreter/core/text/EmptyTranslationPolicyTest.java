package com.curimz.ftbqinterpreter.core.text;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EmptyTranslationPolicyTest {

    @Test
    void acceptsShortAllLetterWords() {
        for (String word : new String[] {"The", "A", "An", "Les", " The "}) {
            assertTrue(EmptyTranslationPolicy.acceptsEmptyTranslation(word), word);
        }
    }

    @Test
    void rejectsNonWordsAndLongerWords() {
        for (String source : new String[] {"Iron Grate", "Kettle", "The Kettle", "12", "...", "", "   ", null}) {
            assertFalse(EmptyTranslationPolicy.acceptsEmptyTranslation(source), String.valueOf(source));
        }
    }
}
