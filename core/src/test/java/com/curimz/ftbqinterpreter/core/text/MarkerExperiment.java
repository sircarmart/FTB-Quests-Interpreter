package com.curimz.ftbqinterpreter.core.text;

import com.curimz.ftbqinterpreter.core.provider.GoogleFreeProvider;
import com.curimz.ftbqinterpreter.core.provider.HttpTransport;
import com.curimz.ftbqinterpreter.core.provider.JdkHttpTransport;
import com.curimz.ftbqinterpreter.core.provider.MyMemoryProvider;
import com.curimz.ftbqinterpreter.core.provider.TranslationException;
import com.curimz.ftbqinterpreter.core.provider.TranslationProvider;
import com.curimz.ftbqinterpreter.core.text.MarkerStyle.Found;
import com.curimz.ftbqinterpreter.core.text.MarkerStyle.Kind;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Manual experiment (needs internet; NOT part of {@code test}): sends quest strings through the live free providers
 * once per marker style and measures how often the markers survive and how close the result stays to a translation
 * of the same sentence without any formatting. Run with {@code ./gradlew :core:markerExperiment}; options via
 * {@code -Pargs="..."}: {@code --providers=google,mymemory --langs=es,de --styles=tags,bracket --real=20}.
 *
 * <p>Real strings come from {@code ftbqi.localFixtures} (local-only, never committed); the detailed log is written
 * to {@code core/build/marker-experiment.txt}. Requests are throttled to below 2 per second.
 */
public final class MarkerExperiment {

    /** Synthetic sentences (ours), safe to quote. */
    static final List<String> SYNTHETIC = List.of(
            "Craft a &6Witch's Cauldron&r to begin your journey.",
            "Right click the &bOld Bookshelf&r with an &eempty bottle&r to collect dust.",
            "Plant &aMoonflower Seeds&r near water, then wait until &dnight&r.",
            "&cWarning:&r the &lRaven Totem&r breaks if you drop it.",
            "Press {key.jump} while holding the &6Feather Charm&r to glide.",
            "Read https://example.com/guide before crafting the &bAlchemy Table&r.");

    static final List<String> ALL_LANGS = List.of("es", "pt", "de", "fr", "ru", "ja", "zh-CN");

    private static final long MIN_GAP_MS = 2_000;
    private static final int MAX_REQUESTS = 300;
    private static long lastRequest;
    private static int sentRequests;

    private MarkerExperiment() {
    }

    // ------------------------------------------------------------------------------------------ styles

    /** A regex style: group "c" = close slash, "id" = number, "s" = self-closing slash. */
    static MarkerStyle regexStyle(String name, boolean paired, IntFunction<String> open, IntFunction<String> close,
            IntFunction<String> point, String regex) {
        Pattern pattern = Pattern.compile(regex);
        return new MarkerStyle() {
            @Override
            public boolean paired() {
                return paired;
            }

            @Override
            public String render(Kind kind, int id) {
                return switch (kind) {
                    case OPEN -> open.apply(id);
                    case CLOSE -> close.apply(id);
                    case POINT -> point.apply(id);
                };
            }

            @Override
            public List<Found> find(String text) {
                List<Found> out = new ArrayList<>();
                Matcher m = pattern.matcher(text);
                while (m.find()) {
                    boolean c = group(m, "c") != null;
                    boolean s = group(m, "s") != null;
                    Kind kind = !paired ? Kind.POINT : c ? Kind.CLOSE : s ? Kind.POINT : Kind.OPEN;
                    if (paired && c && s) {
                        continue;
                    }
                    out.add(new Found(m.start(), m.end(), kind, Integer.parseInt(m.group("id"))));
                }
                return out;
            }

            @Override
            public String toString() {
                return name;
            }
        };
    }

    private static String group(Matcher m, String name) {
        try {
            return m.group(name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static Map<String, MarkerStyle> styles() {
        Map<String, MarkerStyle> s = new LinkedHashMap<>();
        s.put("tags", MarkerStyle.TAGS);
        s.put("tagself", regexStyle("tagself", false, i -> "<x" + i + "/>", i -> "<x" + i + "/>",
                i -> "<x" + i + "/>", "<\\s*[xX]\\s*(?<id>\\d{1,3})\\s*/?\\s*>"));
        s.put("bbcode", regexStyle("bbcode", true, i -> "[" + i + "]", i -> "[/" + i + "]", i -> "[" + i + "/]",
                "\\[\\s*(?<c>/)?\\s*(?<id>\\d{1,3})\\s*(?<s>/)?\\s*]"));
        s.put("bracket", MarkerStyle.BRACKET);
        s.put("brace", regexStyle("brace", false, i -> "{" + i + "}", i -> "{" + i + "}", i -> "{" + i + "}",
                "\\{\\s*(?<id>\\d{1,3})\\s*}"));
        s.put("wbracket", regexStyle("wbracket", false, i -> "⟦" + i + "⟧", i -> "⟦" + i + "⟧",
                i -> "⟦" + i + "⟧", "⟦\\s*(?<id>\\d{1,3})\\s*⟧"));
        s.put("span", regexStyle("span", false, i -> "<span translate=\"no\">" + i + "</span>",
                i -> "<span translate=\"no\">" + i + "</span>", i -> "<span translate=\"no\">" + i + "</span>",
                "<\\s*span[^>]*>\\s*(?<id>\\d{1,3})\\s*<\\s*/\\s*span\\s*>"));
        s.put("pua", new MarkerStyle() {
            @Override
            public boolean paired() {
                return false;
            }

            @Override
            public String render(Kind kind, int id) {
                return String.valueOf((char) (0xE000 + id));
            }

            @Override
            public List<Found> find(String text) {
                List<Found> out = new ArrayList<>();
                for (int i = 0; i < text.length(); i++) {
                    char c = text.charAt(i);
                    if (c > 0xE000 && c <= 0xE0FF) {
                        out.add(new Found(i, i + 1, Kind.POINT, c - 0xE000));
                    }
                }
                return out;
            }

            @Override
            public String toString() {
                return "pua";
            }
        });
        return s;
    }

    // ------------------------------------------------------------------------------------------ main

    public static void main(String[] args) throws Exception {
        Map<String, String> opts = new LinkedHashMap<>();
        for (String a : args) {
            int eq = a.indexOf('=');
            if (a.startsWith("--") && eq > 0) {
                opts.put(a.substring(2, eq), a.substring(eq + 1));
            }
        }
        List<String> providerIds = List.of(opts.getOrDefault("providers", "google").split(","));
        List<String> langs = List.of(opts.getOrDefault("langs", String.join(",", ALL_LANGS)).split(","));
        Map<String, MarkerStyle> allStyles = styles();
        List<String> styleNames = List.of(opts.getOrDefault("styles", String.join(",", allStyles.keySet())).split(","));
        int realCount = Integer.parseInt(opts.getOrDefault("real", "18"));
        int maxLen = Integer.parseInt(opts.getOrDefault("maxlen", "200"));
        boolean dry = opts.containsKey("dry");

        Path outFile = Paths.get(System.getProperty("ftbqi.experimentOut", "build/marker-experiment.txt"));
        Files.createDirectories(outFile.toAbsolutePath().getParent());
        PrintStream log = new PrintStream(Files.newOutputStream(outFile), true, StandardCharsets.UTF_8);
        PrintStream out = new PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true,
                StandardCharsets.UTF_8);

        int synthCount = Integer.parseInt(opts.getOrDefault("synthetic", String.valueOf(SYNTHETIC.size())));
        List<String> strings = new ArrayList<>(SYNTHETIC.subList(0, Math.min(synthCount, SYNTHETIC.size())));
        strings.addAll(realSample(realCount, maxLen));
        log.println("strings: " + strings.size() + " (" + Math.min(synthCount, SYNTHETIC.size()) + " synthetic)");

        if (dry) {
            for (String name : styleNames) {
                FtbTextProtector p = new FtbTextProtector(allStyles.get(name));
                for (String s : strings) {
                    out.println(name + ": " + p.protect(s).segments());
                }
            }
            System.exit(0);
        }

        HttpTransport http = new JdkHttpTransport("experiment");
        Map<String, TranslationProvider> providers = new LinkedHashMap<>();
        providers.put("google", new GoogleFreeProvider(http));
        providers.put("mymemory", new MyMemoryProvider(http));
        providers.put("lingva", new com.curimz.ftbqinterpreter.core.provider.LingvaProvider(http,
                com.curimz.ftbqinterpreter.core.provider.LingvaProvider.DEFAULT_INSTANCES));

        List<String> summary = new ArrayList<>();
        summary.add(String.format("%-9s %-6s %-9s %8s %8s %8s %8s %6s %s", "provider", "lang", "style", "survive",
                "exact", "simJoin", "simEff", "glued", "failures"));
        int requests = 0;
        for (String pid : providerIds) {
            TranslationProvider provider = providers.get(pid);
            for (String lang : langs) {
                // Plain: the same sentences with all formatting removed (the quality reference).
                FtbTextProtector perRunProtector = new FtbTextProtector(null);
                List<String> plainInputs = new ArrayList<>();
                for (String s : strings) {
                    plainInputs.add(plainDisplay(s));
                }
                Result plain = translate(provider, plainInputs, lang);
                requests += plain.requests;

                List<ProtectedText> perRun = new ArrayList<>();
                for (String s : strings) {
                    perRun.add(perRunProtector.protect(s));
                }
                Result perRunResult = translateAll(provider, perRun, lang);
                requests += perRunResult.requests;
                List<String> perRunDisplays = new ArrayList<>();
                int perRunOk = 0;
                double perRunSim = 0;
                for (int i = 0; i < strings.size(); i++) {
                    Optional<String> r = perRunResult.restored.get(i);
                    perRunDisplays.add(r.map(MarkerExperiment::display).orElse(null));
                    if (r.isPresent()) {
                        perRunOk++;
                        perRunSim += similarity(display(r.get()), plain.texts.get(i));
                    }
                }
                summary.add(String.format("%-9s %-6s %-9s %7.0f%% %8s %8.3f %8.3f %6s %s", pid, lang, "per-run",
                        100.0 * perRunOk / strings.size(), "-", perRunSim / Math.max(1, perRunOk),
                        perRunSim / Math.max(1, perRunOk), "-", ""));
                log.println("\n######## " + pid + " " + lang);
                for (int i = 0; i < strings.size(); i++) {
                    log.println("[" + i + "] plain:   " + plain.texts.get(i));
                    log.println("[" + i + "] per-run: " + perRunResult.restored.get(i).orElse("<FAILED>"));
                }

                for (String name : styleNames) {
                    MarkerStyle style = allStyles.get(name);
                    FtbTextProtector protector = new FtbTextProtector(style);
                    List<ProtectedText> joined = new ArrayList<>();
                    for (String s : strings) {
                        joined.add(protector.protect(s));
                    }
                    Result res = translateAll(provider, joined, lang);
                    requests += res.requests;
                    int ok = 0;
                    int exact = 0;
                    int glued = 0;
                    double sim = 0;
                    double eff = 0;
                    Map<String, Integer> reasons = new LinkedHashMap<>();
                    log.println("--- style " + name);
                    for (int i = 0; i < strings.size(); i++) {
                        ProtectedText p = joined.get(i);
                        List<String> raw = res.raw.get(i);
                        Optional<String> restored = res.restored.get(i);
                        boolean markersExact = raw != null && markersExact(style, p.segments(), raw);
                        if (markersExact) {
                            exact++;
                        }
                        if (raw != null && isSpaced(lang)) {
                            glued += countGlued(style, p.segments(), raw);
                        }
                        if (restored.isPresent()) {
                            ok++;
                            double s = similarity(display(restored.get()), plain.texts.get(i));
                            sim += s;
                            eff += s;
                        } else {
                            String reason = raw == null ? "request" : markersExact ? "text/whitespace" : "markers";
                            reasons.merge(reason, 1, Integer::sum);
                            if (perRunDisplays.get(i) != null) {
                                eff += similarity(perRunDisplays.get(i), plain.texts.get(i));
                            }
                        }
                        log.println("[" + i + "] sent:     " + p.segments());
                        log.println("[" + i + "] got:      " + raw);
                        log.println("[" + i + "] restored: " + restored.orElse("<FAILED>"));
                    }
                    summary.add(String.format("%-9s %-6s %-9s %7.0f%% %7.0f%% %8.3f %8.3f %6d %s", pid, lang, name,
                            100.0 * ok / strings.size(), 100.0 * exact / strings.size(), sim / Math.max(1, ok),
                            eff / strings.size(), glued, reasons));
                    out.println(summary.get(summary.size() - 1));
                }
            }
        }
        summary.add("requests: " + requests);
        log.println();
        summary.forEach(log::println);
        out.println();
        summary.forEach(out::println);
        log.close();
        System.exit(0);
    }

    // ------------------------------------------------------------------------------------------ helpers

    private static List<String> realSample(int count, int maxLen) throws IOException {
        String dir = System.getProperty("ftbqi.localFixtures");
        if (count <= 0 || dir == null || !Files.isDirectory(Paths.get(dir))) {
            return List.of();
        }
        List<Path> files;
        try (Stream<Path> walk = Files.walk(Paths.get(dir))) {
            files = walk.filter(p -> p.toString().endsWith(".snbt")).sorted().toList();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (Path f : files) {
            unique.addAll(SnbtTextExtractor.extract(Files.readString(f, StandardCharsets.UTF_8)));
        }
        FtbTextProtector protector = new FtbTextProtector();
        List<String> candidates = new ArrayList<>();
        for (String s : unique) {
            if (s.length() <= maxLen && protector.protect(s).fallback().isPresent()) {
                candidates.add(s);
            }
        }
        Collections.shuffle(candidates, new Random(42));
        return candidates.subList(0, Math.min(count, candidates.size()));
    }

    /** The string as FTB displays it, without any formatting. */
    static String display(String raw) {
        return String.join("", FormattedText.parse(raw).sequence().runDisplays()).replaceAll("\\s+", " ").strip();
    }

    private static String plainDisplay(String raw) {
        return display(raw);
    }

    private static boolean isSpaced(String lang) {
        return !lang.startsWith("ja") && !lang.startsWith("zh");
    }

    private static boolean markersExact(MarkerStyle style, List<String> sent, List<String> got) {
        for (int i = 0; i < sent.size(); i++) {
            List<String> a = keys(style.find(sent.get(i)));
            List<String> b = keys(style.find(got.get(i)));
            Collections.sort(a);
            Collections.sort(b);
            if (!a.equals(b)) {
                return false;
            }
        }
        return true;
    }

    private static List<String> keys(List<Found> found) {
        List<String> out = new ArrayList<>();
        for (Found f : found) {
            out.add(f.kind() + "" + f.id());
        }
        return out;
    }

    /** Markers with a letter directly on both sides (words glued together once the marker is removed). */
    private static int countGlued(MarkerStyle style, List<String> sent, List<String> got) {
        int n = 0;
        for (int i = 0; i < got.size(); i++) {
            String t = got.get(i);
            List<Found> found = style.find(t);
            for (int k = 0; k < found.size(); k++) {
                Found f = found.get(k);
                int before = f.start() - 1;
                int after = f.end();
                // skip over directly adjacent markers
                int kk = k;
                while (kk + 1 < found.size() && found.get(kk + 1).start() == after) {
                    after = found.get(++kk).end();
                }
                if (before >= 0 && after < t.length() && Character.isLetter(t.charAt(before))
                        && Character.isLetter(t.charAt(after))) {
                    // glued in the translation; was it glued in the source too?
                    if (!gluedInSource(style, sent.get(i), f.kind(), f.id())) {
                        n++;
                    }
                }
            }
        }
        return n;
    }

    private static boolean gluedInSource(MarkerStyle style, String sent, Kind kind, int id) {
        List<Found> found = style.find(sent);
        for (int k = 0; k < found.size(); k++) {
            Found f = found.get(k);
            if (f.kind() == kind && f.id() == id) {
                int before = f.start() - 1;
                int after = f.end();
                int kk = k;
                while (kk + 1 < found.size() && found.get(kk + 1).start() == after) {
                    after = found.get(++kk).end();
                }
                return before >= 0 && after < sent.length() && Character.isLetter(sent.charAt(before))
                        && Character.isLetter(sent.charAt(after));
            }
        }
        return false;
    }

    /** 1 - normalised Levenshtein distance (case-insensitive). */
    static double similarity(String a, String b) {
        if (a == null || b == null) {
            return 0;
        }
        a = a.toLowerCase(Locale.ROOT);
        b = b.toLowerCase(Locale.ROOT);
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        int max = Math.max(a.length(), b.length());
        return max == 0 ? 1 : 1.0 - (double) prev[b.length()] / max;
    }

    private static final class Result {
        final List<String> texts = new ArrayList<>();
        final List<List<String>> raw = new ArrayList<>();
        final List<Optional<String>> restored = new ArrayList<>();
        int requests;
    }

    /** Translates every string's segments (batched); restores each string. */
    private static Result translateAll(TranslationProvider p, List<ProtectedText> texts, String lang)
            throws InterruptedException {
        List<String> flat = new ArrayList<>();
        for (ProtectedText t : texts) {
            flat.addAll(t.segments());
        }
        Result r = translate(p, flat, lang);
        int k = 0;
        for (ProtectedText t : texts) {
            int n = t.segments().size();
            List<String> part = new ArrayList<>(r.texts.subList(k, k + n));
            k += n;
            if (part.contains(null)) {
                r.raw.add(null);
                r.restored.add(Optional.empty());
            } else {
                r.raw.add(part);
                r.restored.add(n == 0 ? Optional.of(t.original()) : t.restore(part));
            }
        }
        return r;
    }

    /** Batches by the provider's char limit; on a failed batch splits it in halves (null = untranslated). */
    private static Result translate(TranslationProvider p, List<String> inputs, String lang)
            throws InterruptedException {
        Result r = new Result();
        int limit = Math.min(p.maxCharsPerRequest(), 4000);
        List<String> batch = new ArrayList<>();
        int chars = 0;
        for (String s : inputs) {
            if (!batch.isEmpty() && chars + s.length() + 1 > limit) {
                r.requests += send(p, batch, lang, r.texts);
                batch = new ArrayList<>();
                chars = 0;
            }
            batch.add(s);
            chars += s.length() + 1;
        }
        if (!batch.isEmpty()) {
            r.requests += send(p, batch, lang, r.texts);
        }
        return r;
    }

    private static int send(TranslationProvider p, List<String> batch, String lang, List<String> sink)
            throws InterruptedException {
        if (sentRequests >= MAX_REQUESTS) {
            sink.addAll(Arrays.asList(new String[batch.size()]));
            return 0;
        }
        long wait = lastRequest + MIN_GAP_MS - System.currentTimeMillis();
        if (wait > 0) {
            Thread.sleep(wait);
        }
        lastRequest = System.currentTimeMillis();
        sentRequests++;
        try {
            sink.addAll(p.translate(batch, "en", lang).get(60, TimeUnit.SECONDS));
            return 1;
        } catch (ExecutionException | java.util.concurrent.TimeoutException e) {
            Throwable c = e.getCause();
            String kind = c instanceof TranslationException te ? te.kind().name() : String.valueOf(c);
            System.err.println(p.id() + " " + lang + " batch of " + batch.size() + " failed: " + kind + " "
                    + (c == null ? e : c.getMessage()));
            if (c instanceof TranslationException te && te.kind() == TranslationException.Kind.RATE_LIMITED) {
                System.err.println("Rate limited: stopping the experiment.");
                System.exit(2);
            }
            if (c instanceof TranslationException te && te.kind() == TranslationException.Kind.BAD_RESPONSE
                    && batch.size() > 1) {
                int mid = batch.size() / 2;
                return 1 + send(p, batch.subList(0, mid), lang, sink) + send(p, batch.subList(mid, batch.size()),
                        lang, sink);
            }
            sink.addAll(Arrays.asList(new String[batch.size()]));
            return 1;
        }
    }
}
