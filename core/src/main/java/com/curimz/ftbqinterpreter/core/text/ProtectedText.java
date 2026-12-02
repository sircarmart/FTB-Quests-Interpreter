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
}
