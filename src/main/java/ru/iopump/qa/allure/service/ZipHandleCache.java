package ru.iopump.qa.allure.service;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipFile;

/**
 * A bounded LRU cache of open {@link ZipFile} handles. One handle is shared by all readers of a zip file.
 *
 * <p>Thread safety: one lock guards the map and the use counts. A reader takes a {@link Lease}. A handle is
 * closed only when it is retired (evicted, replaced or invalidated) and no lease uses it. So an eviction never
 * breaks a stream that is in use.
 *
 * <p>Limits: at most {@code maxFiles} open files and {@code maxEntries} entries in total. The handle that was
 * inserted last is never evicted, so a single big zip is always opened.
 *
 * <p>A handle is valid for the file time and the size that it had when it was opened. When the file changes,
 * the next {@link #acquire} opens a new handle. The class does not use {@code jdk.zipfs}.
 */
@Slf4j
final class ZipHandleCache {

    private final int maxFiles;
    private final long maxEntries;
    private final Map<Path, Handle> handles = new LinkedHashMap<>(16, 0.75f, true);
    private final Object lock = new Object();
    private long openEntries;

    ZipHandleCache(int maxFiles, long maxEntries) {
        this.maxFiles = maxFiles;
        this.maxEntries = maxEntries;
    }

    /**
     * Gets a handle of the zip file. The caller must close the lease.
     *
     * @throws NoSuchFileException when the file does not exist
     * @throws IOException         when the file is not a valid zip file
     */
    Lease acquire(Path zip) throws IOException {
        final Path key = zip.toAbsolutePath().normalize();
        synchronized (lock) {
            final BasicFileAttributes attrs;
            try {
                attrs = Files.readAttributes(key, BasicFileAttributes.class);
            } catch (NoSuchFileException e) {
                final Handle old = handles.get(key);
                if (old != null) {
                    retire(old);
                }
                throw e;
            }
            final long mtime = attrs.lastModifiedTime().toMillis();
            final long size = attrs.size();
            Handle handle = handles.get(key);
            if (handle != null && (handle.mtime != mtime || handle.size != size)) {
                retire(handle);
                handle = null;
            }
            if (handle == null) {
                final ZipFile file = new ZipFile(key.toFile());
                handle = new Handle(key, file, mtime, size, file.size());
                handles.put(key, handle);
                openEntries += handle.entries;
                log.debug("Zip handle opened: {}", key.getFileName());
                evictOver(handle);
            }
            handle.refs++;
            return new Lease(handle);
        }
    }

    /** Retires the handle of a zip file, if there is one. */
    void invalidate(Path zip) {
        synchronized (lock) {
            final Handle handle = handles.get(zip.toAbsolutePath().normalize());
            if (handle != null) {
                retire(handle);
            }
        }
    }

    /** Retires all handles. */
    void closeAll() {
        synchronized (lock) {
            for (Handle handle : handles.values().toArray(new Handle[0])) {
                retire(handle);
            }
        }
    }

    int openFiles() {
        synchronized (lock) {
            return handles.size();
        }
    }

    long openEntries() {
        synchronized (lock) {
            return openEntries;
        }
    }

    int refs(Path zip) {
        synchronized (lock) {
            final Handle handle = handles.get(zip.toAbsolutePath().normalize());
            return handle == null ? 0 : handle.refs;
        }
    }

    private void retire(Handle handle) {
        if (handles.remove(handle.key, handle)) {
            openEntries -= handle.entries;
        }
        handle.evicted = true;
        closeIfFree(handle);
    }

    private void evictOver(Handle keep) {
        final Iterator<Handle> it = handles.values().iterator();
        while ((handles.size() > maxFiles || openEntries > maxEntries) && it.hasNext()) {
            final Handle eldest = it.next();
            if (eldest == keep) {
                continue;
            }
            it.remove();
            openEntries -= eldest.entries;
            eldest.evicted = true;
            closeIfFree(eldest);
        }
    }

    private void release(Handle handle) {
        synchronized (lock) {
            handle.refs--;
            closeIfFree(handle);
        }
    }

    private void closeIfFree(Handle handle) {
        if (handle.evicted && handle.refs == 0) {
            try {
                handle.file.close();
                log.debug("Zip handle closed: {}", handle.key.getFileName());
            } catch (IOException e) {
                log.debug("Zip handle was not closed cleanly: {}", handle.key.getFileName(), e);
            }
        }
    }

    private static final class Handle {
        private final Path key;
        private final ZipFile file;
        private final long mtime;
        private final long size;
        private final long entries;
        private int refs;
        private boolean evicted;

        private Handle(Path key, ZipFile file, long mtime, long size, long entries) {
            this.key = key;
            this.file = file;
            this.mtime = mtime;
            this.size = size;
            this.entries = entries;
        }
    }

    /** The use of one handle. Close it when the reader ends. Closing a second time has no effect. */
    final class Lease implements AutoCloseable {
        private final Handle handle;
        private final AtomicBoolean closed = new AtomicBoolean();

        private Lease(Handle handle) {
            this.handle = handle;
        }

        ZipFile zip() {
            return handle.file;
        }

        long lastModifiedMillis() {
            return handle.mtime;
        }

        long length() {
            return handle.size;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                release(handle);
            }
        }
    }
}
