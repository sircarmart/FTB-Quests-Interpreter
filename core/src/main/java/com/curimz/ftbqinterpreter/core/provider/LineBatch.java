package com.curimz.ftbqinterpreter.core.provider;

import com.curimz.ftbqinterpreter.core.provider.TranslationException.Kind;
import com.curimz.ftbqinterpreter.core.text.EmptyTranslationPolicy;
import java.util.ArrayList;
import java.util.List;

/**
 * Packs several texts into one newline-separated request body and splits the translated body back.
 *
 * <p>Only non-blank lines are sent. Blank texts and blank lines inside a text are passed through unchanged, and
 * each line's leading/trailing whitespace is re-applied from the original (translators tend to trim or add spaces
 * around line breaks). Texts that contain newlines are sent as several lines and re-joined afterwards. If the
 * service returns a different number of lines than were sent, {@link #split} throws
 * {@link Kind#BAD_RESPONSE} so the caller can retry the texts one at a time.
 */
final class LineBatch {

    /** One line of one input text: either sent for translation ({@code core != null}) or kept verbatim. */
    private record Part(String lead, String core, String trail, String verbatim) {
    }

    private final List<List<Part>> texts;
    private final List<String> sentLines;

    private LineBatch(List<List<Part>> texts, List<String> sentLines) {
        this.texts = texts;
        this.sentLines = sentLines;
    }

    static LineBatch of(List<String> inputs) {
        List<List<Part>> texts = new ArrayList<>(inputs.size());
        List<String> sent = new ArrayList<>();
        for (String input : inputs) {
            String text = input == null ? "" : input.replace("\r\n", "\n").replace('\r', '\n');
            List<Part> parts = new ArrayList<>();
            for (String line : text.split("\n", -1)) {
                int start = 0;
                int end = line.length();
                while (start < end && Character.isWhitespace(line.charAt(start))) {
                    start++;
                }
                while (end > start && Character.isWhitespace(line.charAt(end - 1))) {
                    end--;
                }
                if (start == end) {
                    parts.add(new Part(null, null, null, line));
                } else {
                    String core = line.substring(start, end);
                    parts.add(new Part(line.substring(0, start), core, line.substring(end), null));
                    sent.add(core);
                }
            }
            texts.add(parts);
        }
        return new LineBatch(texts, sent);
    }

    /** Number of lines that will be sent. */
    int lineCount() {
        return sentLines.size();
    }

    boolean isEmpty() {
        return sentLines.isEmpty();
    }

    List<String> sentLines() {
        return sentLines;
    }

    /** The request text: all non-blank lines joined with {@code '\n'}. */
    String joined() {
        return String.join("\n", sentLines);
    }

    /** Splits a translated body produced from {@link #joined()} and rebuilds every input text. */
    List<String> split(String translated) throws TranslationException {
        if (translated == null) {
            throw new TranslationException(Kind.BAD_RESPONSE, "No translation in response");
        }
        String body = translated.replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = new ArrayList<>(List.of(body.split("\n", -1)));
        // Tolerate a trailing newline added by the service.
        while (lines.size() > sentLines.size() && lines.get(lines.size() - 1).isBlank()) {
            lines.remove(lines.size() - 1);
        }
        if (lines.size() != sentLines.size()) {
            throw new TranslationException(Kind.BAD_RESPONSE,
                    "Line count mismatch: sent " + sentLines.size() + ", got " + lines.size());
        }
        return fromLines(lines);
    }

    /** Rebuilds every input text from one translation per sent line (same order as {@link #sentLines()}). */
    List<String> fromLines(List<String> translatedLines) throws TranslationException {
        if (translatedLines.size() != sentLines.size()) {
            throw new TranslationException(Kind.BAD_RESPONSE,
                    "Line count mismatch: sent " + sentLines.size() + ", got " + translatedLines.size());
        }
        List<String> out = new ArrayList<>(texts.size());
        int i = 0;
        for (List<Part> parts : texts) {
            StringBuilder sb = new StringBuilder();
            for (int p = 0; p < parts.size(); p++) {
                if (p > 0) {
                    sb.append('\n');
                }
                Part part = parts.get(p);
                if (part.core() == null) {
                    sb.append(part.verbatim());
                } else {
                    String t = translatedLines.get(i++);
                    String core = t == null ? "" : t.strip();
                    if (core.isEmpty() && !EmptyTranslationPolicy.acceptsEmptyTranslation(part.core())) {
                        throw new TranslationException(Kind.BAD_RESPONSE, "Empty translation for a line");
                    }
                    sb.append(part.lead()).append(core).append(part.trail());
                }
            }
            out.add(sb.toString());
        }
        return out;
    }
}
