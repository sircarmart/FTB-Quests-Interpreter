package com.curimz.ftbqinterpreter.core.text;

import java.util.List;
import java.util.Optional;

/** A string with nothing to translate; it is kept verbatim as a single protected token. */
final class UntranslatableText extends AbstractProtectedText {

    UntranslatableText(String original) {
        super(original);
    }

    @Override
    public List<String> segments() {
        return List.of();
    }

    @Override
    List<String> protectedTokens() {
        return List.of(original());
    }

    @Override
    Optional<String> rebuild(List<String> translatedSegments) {
        return Optional.of(original());
    }
}
