package com.curimz.ftbqinterpreter.core.text;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * An ordered sequence of protected tokens and text runs: one FTB plain-text line, or the value of one
 * JSON {@code "text"} field. Runs that contain at least one letter become translatable segments; the
 * run's leading/trailing whitespace stays outside the segment and is re-added verbatim on restore.
 * Runs without letters (numbers, punctuation, whitespace) are kept verbatim, like tokens.
 */
final class RunSequence {

    /** Encodes one translated segment into raw form for the target syntax, or rejects it. */
    interface SegmentCodec {
        /**
         * @param originalSegment the segment as sent to the translator
         * @param translated      the translator's output (not null, may carry stray whitespace)
         * @return the raw text to splice in place of the segment, or empty to reject the translation
         */
        Optional<String> encode(String originalSegment, String translated);
    }

    /** Result of {@link #rebuild}: the raw string and what each run is expected to display as. */
    record Rebuilt(String raw, List<String> runDisplays) {
    }

    /** A protected token, kept byte-identical. */
    record Token(String raw) {
    }

    /** A text run: its exact raw bytes and the text it displays as. */
    static final class Run {
        final String raw;
        final String display;
        /** Null when the run has no letters (kept verbatim). */
        final String segment;
        final String leadRaw;
        final String trailRaw;

        Run(String raw, String display) {
            this.raw = raw;
            this.display = display;
            if (TextUtil.hasLetter(display)) {
                this.segment = TextUtil.strip(display);
                int lead = 0;
                while (lead < raw.length() && TextUtil.isWhitespace(raw.charAt(lead))) {
                    lead++;
                }
                int trail = raw.length();
                while (trail > lead && TextUtil.isWhitespace(raw.charAt(trail - 1))) {
                    trail--;
                }
                this.leadRaw = raw.substring(0, lead);
                this.trailRaw = raw.substring(trail);
            } else {
                this.segment = null;
                this.leadRaw = "";
                this.trailRaw = "";
            }
        }
    }

    private final List<Object> pieces;
    private final List<String> segments;
    private final List<String> tokens;

    private RunSequence(List<Object> pieces) {
        this.pieces = pieces;
        List<String> segs = new ArrayList<>();
        List<String> toks = new ArrayList<>();
        for (Object piece : pieces) {
            if (piece instanceof Token token) {
                toks.add(token.raw());
            } else if (((Run) piece).segment != null) {
                segs.add(((Run) piece).segment);
            }
        }
        this.segments = Collections.unmodifiableList(segs);
        this.tokens = Collections.unmodifiableList(toks);
    }

    List<String> segments() {
        return segments;
    }

    /** Every {@link Token} and {@link Run}, in order. */
    List<Object> pieces() {
        return pieces;
    }

    List<String> tokens() {
        return tokens;
    }

    /** The displayed text of every run (translatable or not), in order. */
    List<String> runDisplays() {
        List<String> out = new ArrayList<>();
        for (Object piece : pieces) {
            if (piece instanceof Run run) {
                out.add(run.display);
            }
        }
        return out;
    }

    /**
     * Rebuilds the raw string from {@code translations[from .. from + segments().size())}. A segment whose
     * translation equals the original segment is emitted as its exact original raw run, so an identity
     * translation always reproduces the input byte for byte. A short word may translate to nothing (see
     * {@link EmptyTranslationPolicy}), but only if some other segment still has text: a string whose every
     * segment came back empty is rejected.
     */
    Optional<Rebuilt> rebuild(List<String> translations, int from, SegmentCodec codec) {
        StringBuilder out = new StringBuilder();
        List<String> displays = new ArrayList<>();
        int k = from;
        boolean anyText = false;
        for (Object piece : pieces) {
            if (piece instanceof Token token) {
                out.append(token.raw());
                continue;
            }
            Run run = (Run) piece;
            if (run.segment == null) {
                out.append(run.raw);
                displays.add(run.display);
                continue;
            }
            String translated = translations.get(k++);
            if (translated == null) {
                return Optional.empty();
            }
            if (translated.equals(run.segment)) {
                out.append(run.raw);
                displays.add(run.display);
                anyText = true;
                continue;
            }
            Optional<String> encoded = codec.encode(run.segment, translated);
            if (encoded.isEmpty()) {
                return Optional.empty();
            }
            out.append(run.leadRaw).append(encoded.get()).append(run.trailRaw);
            String stripped = TextUtil.strip(translated);
            anyText |= !stripped.isEmpty();
            String display = run.leadRaw + stripped + run.trailRaw;
            if (!display.isEmpty()) {
                displays.add(display);
            }
        }
        if (k > from && !anyText) {
            return Optional.empty();
        }
        return Optional.of(new Rebuilt(out.toString(), List.copyOf(displays)));
    }

    /** Incrementally builds a sequence; adjacent run characters are merged into one run. */
    static final class Builder {
        private final List<Object> pieces = new ArrayList<>();
        private final StringBuilder runRaw = new StringBuilder();
        private final StringBuilder runDisplay = new StringBuilder();

        /** Appends raw text belonging to the current run that displays as {@code display}. */
        Builder text(String raw, String display) {
            runRaw.append(raw);
            runDisplay.append(display);
            return this;
        }

        Builder text(char rawAndDisplay) {
            runRaw.append(rawAndDisplay);
            runDisplay.append(rawAndDisplay);
            return this;
        }

        Builder token(String raw) {
            finishRun();
            pieces.add(new Token(raw));
            return this;
        }

        private void finishRun() {
            if (runRaw.length() > 0) {
                pieces.add(new Run(runRaw.toString(), runDisplay.toString()));
                runRaw.setLength(0);
                runDisplay.setLength(0);
            }
        }

        RunSequence build() {
            finishRun();
            return new RunSequence(List.copyOf(pieces));
        }
    }
}
