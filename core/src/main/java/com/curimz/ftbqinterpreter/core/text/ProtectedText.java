package com.curimz.ftbqinterpreter.core.text;

import java.util.List;
import java.util.Optional;

/** Result of {@link TextProtector#protect(String)}. Immutable. */
public interface ProtectedText {

    /** The original raw string. */
    String original();

    /** False when there is nothing to translate; {@link #segments()} is then empty. */
    boolean isTranslatable();

    /** Plain text runs to send to a translator, in order. */
    List<String> segments();

    /**
     * Rebuilds the raw string with each segment replaced by its translation.
     *
     * @param translatedSegments same size and order as {@link #segments()}
     * @return the rebuilt raw string, or empty if the translations fail validation (wrong count, injected
     *         format codes, unbalanced braces, broken JSON...) — callers then keep {@link #original()}
     */
    Optional<String> restore(List<String> translatedSegments);

    /**
     * A safer protected form of the same {@link #original()} to translate instead when {@link #restore} rejects
     * the translations of this one. For example, a form whose segments are whole sentences with inline markers
     * standing in for format codes falls back to one segment per plain text run, which costs sentence context
     * but cannot misplace a code. The fallback's segments differ, so it needs a new translator call.
     *
     * @return the fallback form, or empty when there is none (a failed restore then keeps the original)
     */
    default Optional<ProtectedText> fallback() {
        return Optional.empty();
    }
}
