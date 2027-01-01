package org.dvare.dynamic.compiler;

import org.dvare.dynamic.resources.StringSource;

import javax.tools.JavaFileObject;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Per-compiler LRU of complete, diagnostic-free string builds. Never retains generated classes. */
final class CompilationCache {
    private final Map<Map<String, String>, Map<String, byte[]>> entries = new LinkedHashMap<>(16, 0.75f, true);
    private int capacity;
    private long hits;

    /** Changing capacity starts with an empty cache. */
    void configure(int capacity) {
        if (capacity < 0) {
            throw new IllegalArgumentException("Negative cache capacity");
        }
        this.capacity = capacity;
        clear();
    }

    /** Drop snapshots after configuration or external dependency changes. */
    void clear() {
        entries.clear();
    }

    /** Count successful bytecode lookups over the compiler's lifetime. */
    long hits() {
        return hits;
    }

    /** Only immutable named strings with a known, complete source set are eligible. */
    Map<String, String> key(List<JavaFileObject> sources) throws IOException {
        if (capacity == 0 || sources.isEmpty()) {
            return Map.of();
        }
        Map<String, String> key = new LinkedHashMap<>();
        for (JavaFileObject file : sources) {
            if (file.getClass() != StringSource.class) {
                return Map.of();
            }
            StringSource source = (StringSource) file;
            if (key.put(source.getClassName(), source.getCharContent(false).toString()) != null) {
                return Map.of();
            }
        }
        return Map.copyOf(key);
    }

    /** Read only byte arrays, so every hit still creates distinct class identities. */
    Map<String, byte[]> lookup(Map<String, String> key) {
        Map<String, byte[]> bytes = entries.get(key);
        if (bytes != null) {
            hits++;
        }
        return bytes;
    }

    /** Retain at most the configured number of complete generations. */
    void store(Map<String, String> key, Map<String, byte[]> bytes) {
        entries.put(key, bytes);
        if (entries.size() > capacity) {
            entries.remove(entries.keySet().iterator().next());
        }
    }
}
