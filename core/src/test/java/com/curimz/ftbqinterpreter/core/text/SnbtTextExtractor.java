package com.curimz.ftbqinterpreter.core.text;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Test helper: pulls the displayable quest strings out of FTB Quests SNBT. Values of the keys
 * {@code title}, {@code subtitle}, {@code description}, {@code hover} and {@code lock_message} are collected,
 * whether given as one string or a list of strings. Quoted strings elsewhere (e.g. item NBT) are skipped.
 */
final class SnbtTextExtractor {

    static final Set<String> TEXT_KEYS = Set.of("title", "subtitle", "description", "hover", "lock_message");

    private final String s;
    private int pos;

    private SnbtTextExtractor(String s) {
        this.s = s;
    }

    static List<String> extract(String snbt) {
        return new SnbtTextExtractor(snbt).run();
    }

    private List<String> run() {
        List<String> out = new ArrayList<>();
        while (pos < s.length()) {
            char c = s.charAt(pos);
            if (c == '"' || c == '\'') {
                readString();
            } else if (isKeyChar(c)) {
                int start = pos;
                while (pos < s.length() && isKeyChar(s.charAt(pos))) {
                    pos++;
                }
                String key = s.substring(start, pos);
                skipWs();
                if (pos < s.length() && s.charAt(pos) == ':' && TEXT_KEYS.contains(key)) {
                    pos++;
                    skipWs();
                    readValue(out);
                }
            } else {
                pos++;
            }
        }
        return out;
    }

    private void readValue(List<String> out) {
        if (pos >= s.length()) {
            return;
        }
        char c = s.charAt(pos);
        if (c == '"' || c == '\'') {
            out.add(readString());
        } else if (c == '[') {
            pos++;
            while (pos < s.length()) {
                skipWs();
                char d = s.charAt(pos);
                if (d == ']') {
                    pos++;
                    return;
                }
                if (d == ',') {
                    pos++;
                } else if (d == '"' || d == '\'') {
                    out.add(readString());
                } else {
                    return; // not a list of strings
                }
            }
        }
    }

    private String readString() {
        char quote = s.charAt(pos++);
        StringBuilder sb = new StringBuilder();
        while (pos < s.length()) {
            char c = s.charAt(pos++);
            if (c == '\\' && pos < s.length()) {
                sb.append(s.charAt(pos++));
            } else if (c == quote) {
                break;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private void skipWs() {
        while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
            pos++;
        }
    }

    private static boolean isKeyChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '.' || c == '+';
    }
}
