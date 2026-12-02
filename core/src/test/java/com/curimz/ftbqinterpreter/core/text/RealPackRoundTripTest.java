package com.curimz.ftbqinterpreter.core.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Optional round-trip over real quest files. Runs only when the system property {@code ftbqi.localFixtures}
 * points to an existing directory (local-only, never committed; set via {@code -Pftbqi.localFixtures=<dir>}).
 * Writes statistics to {@code build/reports/ftbqi/real-pack-stats.txt}.
 */
class RealPackRoundTripTest {

    @Test
    void everyRealStringRoundTrips() throws IOException {
        String dir = System.getProperty("ftbqi.localFixtures");
        Assumptions.assumeTrue(dir != null && Files.isDirectory(Paths.get(dir)), "no local fixtures");
        List<Path> files;
        try (Stream<Path> walk = Files.walk(Paths.get(dir))) {
            files = walk.filter(p -> p.toString().endsWith(".snbt")).sorted().toList();
        }
        Assumptions.assumeFalse(files.isEmpty(), "no .snbt files under " + dir);

        TextProtector protector = new FtbTextProtector();
        List<String> all = new ArrayList<>();
        for (Path f : files) {
            all.addAll(SnbtTextExtractor.extract(Files.readString(f, StandardCharsets.UTF_8)));
        }
        Set<String> unique = new LinkedHashSet<>(all);

        int translatable = 0;
        int segments = 0;
        int segmentChars = 0;
        int json = 0;
        int withCodes = 0;
        int identityFailures = 0;
        int upperFailures = 0;
        List<String> untranslatableNonBlank = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        for (String raw : unique) {
            ProtectedText p = protector.protect(raw);
            if (FtbTextProtector.JSON_TEXT_PATTERN.matcher(raw).find()) {
                json++;
            }
            if (raw.indexOf('&') >= 0 || raw.indexOf('§') >= 0) {
                withCodes++;
            }
            if (!p.restore(TextFixtures.translateAll(p, TextFixtures.IDENTITY)).equals(Optional.of(raw))) {
                identityFailures++;
                failures.add("identity: " + raw);
            }
            if (!p.isTranslatable()) {
                if (!raw.isBlank()) {
                    untranslatableNonBlank.add(raw);
                }
                continue;
            }
            translatable++;
            segments += p.segments().size();
            segmentChars += p.segments().stream().mapToInt(String::length).sum();
            Optional<String> upper = p.restore(TextFixtures.translateAll(p, TextFixtures.UPPER));
            if (upper.isEmpty()
                    || !TextFixtures.tokens(protector.protect(upper.get())).equals(TextFixtures.tokens(p))) {
                upperFailures++;
                failures.add("upper: " + raw);
            }
        }

        StringBuilder report = new StringBuilder();
        report.append("SNBT files: ").append(files.size()).append('\n');
        report.append("strings (title/subtitle/description/hover/lock_message): ").append(all.size()).append('\n');
        report.append("unique strings: ").append(unique.size()).append('\n');
        report.append("translatable: ").append(translatable).append('\n');
        report.append("segments: ").append(segments).append(" (").append(segmentChars).append(" chars)\n");
        report.append("strings with & or §: ").append(withCodes).append('\n');
        report.append("JSON components: ").append(json).append('\n');
        report.append("identity round-trip failures: ").append(identityFailures).append('\n');
        report.append("upper-case token failures: ").append(upperFailures).append('\n');
        report.append("non-blank untranslatable: ").append(untranslatableNonBlank.size()).append('\n');
        String reportDir = System.getProperty("ftbqi.reportDir");
        if (reportDir != null) {
            Path out = Paths.get(reportDir, "real-pack-stats.txt");
            Files.createDirectories(out.getParent());
            List<String> lines = new ArrayList<>(List.of(report.toString()));
            lines.add("--- non-blank untranslatable (local only, do not commit) ---");
            lines.addAll(untranslatableNonBlank);
            lines.add("--- failures ---");
            lines.addAll(failures);
            Files.write(out, lines, StandardCharsets.UTF_8);
        }
        System.out.println(report);

        assertTrue(unique.size() > 0);
        assertEquals(0, identityFailures, () -> String.join("\n", failures));
        assertEquals(0, upperFailures, () -> String.join("\n", failures));
    }
}
