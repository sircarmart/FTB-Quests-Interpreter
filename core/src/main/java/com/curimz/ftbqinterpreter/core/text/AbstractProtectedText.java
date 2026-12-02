package com.curimz.ftbqinterpreter.core.text;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Common behaviour of the {@link ProtectedText} implementations produced by {@link FtbTextProtector}. */
abstract class AbstractProtectedText implements ProtectedText {

    private final String original;

    AbstractProtectedText(String original) {
        this.original = original;
    }

    @Override
    public final String original() {
        return original;
    }

    @Override
    public boolean isTranslatable() {
        return !segments().isEmpty();
    }

    /** Everything that must survive byte-identical and in order (codes, components, JSON skeleton...). */
    abstract List<String> protectedTokens();

    /** Rebuild with a list already checked for size and nulls. */
    abstract Optional<String> rebuild(List<String> translatedSegments);

    @Override
    public final Optional<String> restore(List<String> translatedSegments) {
        if (translatedSegments == null || translatedSegments.size() != segments().size()) {
            return Optional.empty();
        }
        for (String s : translatedSegments) {
            if (s == null) {
                return Optional.empty();
            }
        }
        if (translatedSegments.isEmpty()) {
            return Optional.of(original);
        }
        try {
            return rebuild(translatedSegments);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "{original=" + original + ", segments=" + segments() + "}";
    }

    @Override
    public boolean equals(Object o) {
        return o != null && o.getClass() == getClass() && Objects.equals(((AbstractProtectedText) o).original, original);
    }

    @Override
    public int hashCode() {
        return original.hashCode();
    }
}
