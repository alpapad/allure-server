package ru.iopump.qa.allure.service;

import io.qameta.allure.ReportGenerationException;
import io.qameta.allure.output.ReportOutput;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Serves the attachments of a live version in incremental mode. The live version zip holds no attachment. It
 * holds the map {@code data/live-attachments.json}: attachment source to file name in the run storage. This class
 * reads the map, finds the file in the run segments ({@link RunFileStore#find}) and gives a resource for it.
 *
 * <p>Security: the file name comes only from the map, never from the request. A source that is not in the map
 * gives nothing, so no other file of the run (a result JSON, the executor file) can be read through this class.
 * A map value with a path separator or {@code ..} is refused too.
 *
 * <p>Locks: the class holds no lock of the run and keeps no file of its own. It has its own cache of open segment
 * files, separate from the cache of the live versions.
 *
 * <p>Thread safety: the class is thread safe.
 */
@Slf4j
@Component
public final class LiveAttachments implements LiveVersionStore.RemovalListener {

    static final String MAP_ENTRY = "data/live-attachments.json";
    static final String ATTACHMENTS_PREFIX = "data/attachments/";
    private static final int MAX_MAPS = 8;
    /** The most open segment files. A run has one segment for each push (a real run had 549); a file handle is cheap. */
    static final int MAX_OPEN_SEGMENTS = 256;
    private static final long MAX_OPEN_ENTRIES = 1_000_000L;

    private final LiveVersionStore versions;
    private final RunFileStore files;
    private final ObjectMapper mapper;
    private final ZipHandleCache cache = new ZipHandleCache(MAX_OPEN_SEGMENTS, MAX_OPEN_ENTRIES);

    /** An LRU of the maps. A version zip never changes and a number is never reused, so an entry is never stale. */
    private final Map<Key, Map<String, String>> maps = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, Map<String, String>> eldest) {
            return size() > MAX_MAPS;
        }
    };

    private record Key(UUID runId, int version) {
    }

    @Autowired
    public LiveAttachments(LiveVersionStore versions, RunFileStore files, ObjectMapper mapper) {
        this.versions = versions;
        this.files = files;
        this.mapper = mapper;
        versions.addRemovalListener(this);
    }

    /**
     * Finds the attachment of a live version.
     *
     * @param entryName the zip entry name {@code data/attachments/<source>}; the caller checked it with
     *                  {@link ReportOutput#checkName(String)}
     * @return the resource, or empty when the version, the source or the file does not exist
     */
    public Optional<ZipEntryResource> open(UUID runId, int version, String entryName) {
        if (entryName == null || !entryName.startsWith(ATTACHMENTS_PREFIX)
            || !Files.isRegularFile(versions.zipPath(runId, version))) {
            return Optional.empty();
        }
        final String source = entryName.substring(ATTACHMENTS_PREFIX.length());
        final String fileName = map(runId, version).get(source);
        if (fileName == null || !safeName(fileName)) {
            return Optional.empty();
        }
        final String what = "Segment of run '" + runId + "'";
        Optional<RunFileStore.StoredFile> stored = files.find(runId, fileName);
        for (int attempt = 0; attempt < 2 && stored.isPresent(); attempt++) {
            final RunFileStore.StoredFile file = stored.get();
            final Optional<ZipEntryResource> resource =
                ZipEntries.open(cache, file.segment(), file.name(), source, what);
            if (resource.isPresent()) {
                return resource;
            }
            // A compaction or a delete can remove the segment between find and open. Find again, once.
            stored = files.find(runId, fileName);
        }
        return Optional.empty();
    }

    private static boolean safeName(String fileName) {
        if (fileName.isEmpty() || fileName.indexOf('/') >= 0 || fileName.indexOf('\\') >= 0
            || fileName.contains("..")) {
            return false;
        }
        try {
            ReportOutput.checkName(fileName);
            return true;
        } catch (ReportGenerationException e) {
            return false;
        }
    }

    private Map<String, String> map(UUID runId, int version) {
        final Key key = new Key(runId, version);
        synchronized (maps) {
            final Map<String, String> cached = maps.get(key);
            if (cached != null) {
                return cached;
            }
        }
        final Map<String, String> loaded = load(runId, version);
        // An error result (null) is not cached: the next request reads the map again.
        if (loaded == null) {
            return Map.of();
        }
        synchronized (maps) {
            maps.put(key, loaded);
        }
        return loaded;
    }

    /** Returns the map, an empty map when the version has none, or null when the read failed. */
    private Map<String, String> load(UUID runId, int version) {
        final Optional<ZipEntryResource> entry = versions.openEntry(runId, version, MAP_ENTRY);
        if (entry.isEmpty()) {
            // A version of the full mode has no map.
            return Map.of();
        }
        try (InputStream in = entry.get().getInputStream()) {
            return Map.copyOf(mapper.readValue(in, new TypeReference<Map<String, String>>() {
            }));
        } catch (IOException | RuntimeException e) {
            log.warn("Run {}: the attachment map of the live version {} cannot be read: {}", runId, version,
                e.toString());
            return null;
        }
    }

    @Override
    public void versionRemoved(UUID runId, int version) {
        synchronized (maps) {
            maps.remove(new Key(runId, version));
        }
    }

    @Override
    public void runRemoved(UUID runId) {
        synchronized (maps) {
            maps.keySet().removeIf(key -> key.runId().equals(runId));
        }
    }

    @PreDestroy
    void close() {
        cache.closeAll();
    }
}
