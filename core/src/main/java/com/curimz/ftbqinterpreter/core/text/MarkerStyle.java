package com.curimz.ftbqinterpreter.core.text;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How protected tokens are written inside a joined {@link SentenceText} segment, and how they are found again in
 * a translation. Markers must never contain a newline (providers batch texts one per line).
 */
public interface MarkerStyle {

    /** Role of a marker: the start or end of a formatted span, or a stand-alone token. */
    enum Kind {
        OPEN, CLOSE, POINT
    }

    /** A marker found in translated text at {@code [start, end)}. */
    record Found(int start, int end, Kind kind, int id) {
    }

    /** True when formatted spans are written as open/close pairs; otherwise every token is a point marker. */
    boolean paired();

    String render(Kind kind, int id);

    /** Every marker in {@code text}, in order. Text that merely resembles a marker is left to validation. */
    List<Found> find(String text);

    /** Numbered bracket point markers, for providers that preserve bracket syntax more reliably. */
    MarkerStyle BRACKET = new MarkerStyle() {
        private final Pattern pattern = Pattern.compile("\\[\\s*(\\d{1,3})\\s*]");

        @Override
        public boolean paired() {
            return false;
        }

        @Override
        public String render(Kind kind, int id) {
            return "[" + id + "]";
        }

        @Override
        public List<Found> find(String text) {
            List<Found> out = new ArrayList<>();
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                out.add(new Found(matcher.start(), matcher.end(), Kind.POINT, Integer.parseInt(matcher.group(1))));
            }
            return out;
        }
    };

    /**
     * XML-like tags: {@code <x1>…</x1>} around a formatted span, {@code <x2/>} for a stand-alone token. Paired
     * tags keep explicit span boundaries when a provider reorders a sentence. Parsing tolerates case changes and
     * spaces inside a tag ({@code </ X1 >}).
     */
    MarkerStyle TAGS = new MarkerStyle() {
        private final Pattern pattern = Pattern.compile("<\\s*(/)?\\s*[xX]\\s*(\\d{1,3})\\s*(/)?\\s*>");

        @Override
        public boolean paired() {
            return true;
        }

        @Override
        public String render(Kind kind, int id) {
            return switch (kind) {
                case OPEN -> "<x" + id + ">";
                case CLOSE -> "</x" + id + ">";
                case POINT -> "<x" + id + "/>";
            };
        }

        @Override
        public List<Found> find(String text) {
            List<Found> out = new ArrayList<>();
            Matcher m = pattern.matcher(text);
            while (m.find()) {
                boolean close = m.group(1) != null;
                boolean self = m.group(3) != null;
                if (close && self) {
                    continue; // "</x1/>": not a marker; validation rejects the stray '<'
                }
                Kind kind = close ? Kind.CLOSE : self ? Kind.POINT : Kind.OPEN;
                out.add(new Found(m.start(), m.end(), kind, Integer.parseInt(m.group(2))));
            }
            return out;
        }

        @Override
        public String toString() {
            return "tags";
        }
    };
}
