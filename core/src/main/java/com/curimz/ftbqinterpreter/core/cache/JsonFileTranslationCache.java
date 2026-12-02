package com.curimz.ftbqinterpreter.core.cache;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.Writer;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Persistent {@link TranslationCache} for one Minecraft locale, stored as {@code <dir>/<mc_locale>.json} (PLAN
 * §3.2):
 * <pre>
 * { "&lt;key&gt;": { "t": "&lt;translated&gt;", "p": "&lt;provider id&gt;", "v": 1 }, ... }
 * </pre>
 * The key is the first 32 hex chars (128 bits) of the SHA-256 of the exact original string (UTF-8), so it
 * works across packs and survives quest reordering. Entries with a different schema version are ignored.
 *
 * <ul>
 *   <li>Thread-safe: entries live in a {@link ConcurrentHashMap}; writes are serialized on an internal lock.</li>
 *   <li>Loaded eagerly (once) on construction; a missing file means an empty cache. A corrupt file is moved
 *       aside to {@code <mc_locale>.json.corrupt} and the cache starts empty.</li>
 *   <li>Debounced writes: {@link #put} marks the cache dirty and, if a scheduler was given, schedules a single
 *       flush {@code flushDelay} later; {@link #flush()} writes immediately. Without a scheduler, only explicit
 *       {@link #flush()} calls write.</li>
 *   <li>Atomic writes: a temp file in the same directory is moved over the target with
 *       {@link StandardCopyOption#ATOMIC_MOVE}, falling back to a plain replacing move.</li>
 *   <li>I/O failures are logged via {@link System.Logger} and never thrown.</li>
 * </ul>
 */
public final class JsonFileTranslationCache implements TranslationCache {

    /** Schema version stored in every entry ({@code "v"}). */
    public static final int SCHEMA_VERSION = 1;

    private static final Logger LOG = System.getLogger(JsonFileTranslationCache.class.getName());
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Pattern SAFE_LOCALE = Pattern.compile("[a-z0-9_\\-]{1,32}");
    private static final int KEY_HEX_CHARS = 32;

    private record Entry(String translated, String providerId) {
    }

    private final String locale;
    private final Path file;
    private final ScheduledExecutorService scheduler;
    private final long flushDelayMillis;
    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final Object ioLock = new Object();
    private final Object scheduleLock = new Object();
    /** Incremented on every mutation; compared with {@link #savedVersion} to know whether a write is needed. */
    private final AtomicLong version = new AtomicLong();
    private long savedVersion;
    private ScheduledFuture<?> pendingFlush;

    /** Cache that only writes on explicit {@link #flush()}. */
    public JsonFileTranslationCache(Path directory, String locale) {
        this(directory, locale, null, 0, TimeUnit.MILLISECONDS);
    }

    /**
     * @param directory  cache directory (created on first write)
     * @param locale     Minecraft locale code, e.g. {@code "es_mx"}; becomes the file name
     * @param scheduler  executor used for debounced flushes, or {@code null} to only write on {@link #flush()};
     *                   not shut down by this class
     * @param flushDelay how long after the first unsaved change a scheduled flush runs
     */
    public JsonFileTranslationCache(Path directory, String locale, ScheduledExecutorService scheduler,
            long flushDelay, TimeUnit unit) {
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(locale, "locale");
        String normalized = locale.toLowerCase(java.util.Locale.ROOT);
        if (!SAFE_LOCALE.matcher(normalized).matches()) {
            throw new IllegalArgumentException("Invalid locale code: " + locale);
        }
        this.locale = normalized;
        this.file = directory.resolve(normalized + ".json");
        this.scheduler = scheduler;
        this.flushDelayMillis = Math.max(0, unit.toMillis(flushDelay));
        load();
    }

    @Override
    public String locale() {
        return locale;
    }

    /** The JSON file backing this cache. */
    public Path file() {
        return file;
    }

    /** Number of cached entries. */
    public int size() {
        return entries.size();
    }

    @Override
    public Optional<String> get(String original) {
        if (original == null) {
            return Optional.empty();
        }
        Entry e = entries.get(key(original));
        return e == null ? Optional.empty() : Optional.of(e.translated());
    }

    @Override
    public void put(String original, String translated, String providerId) {
        Objects.requireNonNull(original, "original");
        Objects.requireNonNull(translated, "translated");
        Entry entry = new Entry(translated, providerId == null ? "" : providerId);
        Entry previous = entries.put(key(original), entry);
        if (!entry.equals(previous)) {
            markDirty();
        }
    }

    @Override
    public void flush() {
        synchronized (scheduleLock) {
            if (pendingFlush != null) {
                pendingFlush.cancel(false);
                pendingFlush = null;
            }
        }
        write();
    }

    @Override
    public void clear() {
        synchronized (scheduleLock) {
            if (pendingFlush != null) {
                pendingFlush.cancel(false);
                pendingFlush = null;
            }
        }
        synchronized (ioLock) {
            entries.clear();
            savedVersion = version.incrementAndGet();
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                LOG.log(Level.WARNING, "Could not delete translation cache " + file, e);
            }
        }
    }

    /** Hex SHA-256 of the UTF-8 bytes of {@code original}, truncated to 32 chars (128 bits). */
    public static String key(String original) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(original.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, KEY_HEX_CHARS);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private void markDirty() {
        version.incrementAndGet();
        if (scheduler == null) {
            return;
        }
        synchronized (scheduleLock) {
            if (pendingFlush == null || pendingFlush.isDone()) {
                try {
                    pendingFlush = scheduler.schedule(this::scheduledFlush, flushDelayMillis, TimeUnit.MILLISECONDS);
                } catch (RuntimeException e) {
                    // Scheduler shut down: changes are written on the next explicit flush().
                    LOG.log(Level.DEBUG, "Could not schedule translation cache flush", e);
                }
            }
        }
    }

    private void scheduledFlush() {
        synchronized (scheduleLock) {
            pendingFlush = null;
        }
        write();
    }

    private void write() {
        synchronized (ioLock) {
            long target = version.get();
            if (target == savedVersion) {
                return;
            }
            Map<String, Entry> snapshot = new TreeMap<>(entries);
            JsonObject json = new JsonObject();
            for (Map.Entry<String, Entry> e : snapshot.entrySet()) {
                JsonObject value = new JsonObject();
                value.addProperty("t", e.getValue().translated());
                value.addProperty("p", e.getValue().providerId());
                value.addProperty("v", SCHEMA_VERSION);
                json.add(e.getKey(), value);
            }
            Path tmp = null;
            try {
                Path dir = file.toAbsolutePath().getParent();
                Files.createDirectories(dir);
                tmp = Files.createTempFile(dir, locale + ".", ".tmp");
                try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                    GSON.toJson(json, w);
                }
                moveIntoPlace(tmp, file);
                tmp = null;
                savedVersion = target;
            } catch (IOException | RuntimeException e) {
                LOG.log(Level.WARNING, "Could not write translation cache " + file, e);
            } finally {
                if (tmp != null) {
                    try {
                        Files.deleteIfExists(tmp);
                    } catch (IOException ignored) {
                        // best effort
                    }
                }
            }
        }
    }

    private static void moveIntoPlace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // Windows can refuse ATOMIC_MOVE over an existing file that is briefly locked (e.g. by an indexer).
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void load() {
        String content;
        try {
            content = Files.readString(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            return;
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Could not read translation cache " + file + "; starting empty", e);
            return;
        }
        try {
            JsonObject json = JsonParser.parseString(content).getAsJsonObject();
            for (Map.Entry<String, JsonElement> e : json.entrySet()) {
                if (!e.getValue().isJsonObject()) {
                    continue;
                }
                JsonObject value = e.getValue().getAsJsonObject();
                JsonElement t = value.get("t");
                JsonElement p = value.get("p");
                JsonElement v = value.get("v");
                if (t == null || !t.isJsonPrimitive() || v == null || !v.isJsonPrimitive()
                        || !v.getAsJsonPrimitive().isNumber() || v.getAsInt() != SCHEMA_VERSION) {
                    continue;
                }
                String provider = p != null && p.isJsonPrimitive() ? p.getAsString() : "";
                entries.put(e.getKey(), new Entry(t.getAsString(), provider));
            }
        } catch (RuntimeException e) {
            entries.clear();
            Path backup = file.resolveSibling(file.getFileName() + ".corrupt");
            LOG.log(Level.WARNING, "Translation cache " + file + " is corrupt; moved to " + backup
                    + " and starting empty", e);
            try {
                Files.move(file, backup, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException moveFailure) {
                LOG.log(Level.WARNING, "Could not back up corrupt translation cache " + file, moveFailure);
            }
        }
    }
}
