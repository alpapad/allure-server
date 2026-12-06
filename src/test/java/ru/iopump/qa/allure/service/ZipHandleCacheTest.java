package ru.iopump.qa.allure.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ZipHandleCacheTest {

    @TempDir
    Path dir;

    private Path zip(String name, int entries) throws IOException {
        final Map<String, String> content = new LinkedHashMap<>();
        for (int i = 0; i < entries; i++) {
            content.put("f" + i + ".txt", "data " + name + i);
        }
        return ZipTestSupport.zip(dir.resolve(name), content);
    }

    @Test
    @DisplayName("should share one handle between two leases of one zip")
    void leasesShareOneHandle() throws IOException {
        final Path a = zip("a.zip", 1);
        final ZipHandleCache cache = new ZipHandleCache(4, 100);

        try (ZipHandleCache.Lease first = cache.acquire(a); ZipHandleCache.Lease second = cache.acquire(a)) {
            assertThat(first.zip()).isSameAs(second.zip());
            assertThat(cache.openFiles()).isEqualTo(1);
            assertThat(cache.refs(a)).isEqualTo(2);
        }
        assertThat(cache.refs(a)).isZero();
        assertThat(cache.openFiles()).isEqualTo(1);
    }

    @Test
    @DisplayName("should retire the least recently used handle when there are too many files")
    void evictsByFileCount() throws IOException {
        final Path a = zip("a.zip", 1);
        final Path b = zip("b.zip", 1);
        final Path c = zip("c.zip", 1);
        final ZipHandleCache cache = new ZipHandleCache(2, 100);
        cache.acquire(a).close();
        cache.acquire(b).close();
        cache.acquire(a).close();

        cache.acquire(c).close();

        assertThat(cache.openFiles()).isEqualTo(2);
        assertThat(cache.refs(b)).isZero();
        // a and c stay: b was the least recently used
        try (ZipHandleCache.Lease lease = cache.acquire(a)) {
            assertThat(cache.openFiles()).isEqualTo(2);
            assertThat(lease.zip().size()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("should evict by entry count, and open a single zip above the limit")
    void evictsByEntryCount() throws IOException {
        final Path a = zip("a.zip", 3);
        final Path b = zip("b.zip", 3);
        final Path big = zip("big.zip", 10);
        final ZipHandleCache cache = new ZipHandleCache(10, 5);

        cache.acquire(a).close();
        cache.acquire(b).close();
        assertThat(cache.openFiles()).isEqualTo(1);
        assertThat(cache.openEntries()).isEqualTo(3);

        try (ZipHandleCache.Lease lease = cache.acquire(big)) {
            assertThat(lease.zip().size()).isEqualTo(10);
            assertThat(cache.openFiles()).isEqualTo(1);
            assertThat(cache.openEntries()).isEqualTo(10);
        }
    }

    @Test
    @DisplayName("should keep a retired handle readable until its last lease is closed")
    void retiredHandleStaysReadable() throws IOException {
        final Path a = zip("a.zip", 1);
        final Path b = zip("b.zip", 1);
        final ZipHandleCache cache = new ZipHandleCache(1, 100);
        final ZipHandleCache.Lease lease = cache.acquire(a);
        final InputStream in = lease.zip().getInputStream(lease.zip().getEntry("f0.txt"));

        cache.acquire(b).close();

        assertThat(cache.openFiles()).isEqualTo(1);
        assertThat(new String(in.readAllBytes())).isEqualTo("data a.zip0");
        final var retired = lease.zip();
        lease.close();
        assertThatThrownBy(() -> retired.getEntry("f0.txt")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("should open a new handle when the file was replaced")
    void replacedFileGetsNewHandle() throws IOException {
        final Path a = zip("a.zip", 1);
        final ZipHandleCache cache = new ZipHandleCache(4, 100);
        final var first = cache.acquire(a);
        final var oldZip = first.zip();
        first.close();

        ZipTestSupport.zip(a, Map.of("f0.txt", "new", "f1.txt", "more"));
        Files.setLastModifiedTime(a, FileTime.fromMillis(System.currentTimeMillis() + 5_000));

        try (var second = cache.acquire(a)) {
            assertThat(second.zip()).isNotSameAs(oldZip);
            assertThat(second.zip().size()).isEqualTo(2);
        }
        assertThat(cache.openFiles()).isEqualTo(1);
        assertThat(cache.openEntries()).isEqualTo(2);
    }

    @Test
    @DisplayName("should retire the handle on invalidate and when the file is gone")
    void invalidateAndMissingFile() throws IOException {
        final Path a = zip("a.zip", 1);
        final Path b = zip("b.zip", 1);
        final ZipHandleCache cache = new ZipHandleCache(4, 100);
        cache.acquire(a).close();
        cache.acquire(b).close();

        cache.invalidate(a);
        assertThat(cache.openFiles()).isEqualTo(1);

        Files.delete(b);
        assertThatThrownBy(() -> cache.acquire(b)).isInstanceOf(NoSuchFileException.class);
        assertThat(cache.openFiles()).isZero();
        assertThat(cache.openEntries()).isZero();
    }

    @Test
    @DisplayName("should release only once when a lease is closed twice")
    void closeTwiceReleasesOnce() throws IOException {
        final Path a = zip("a.zip", 1);
        final ZipHandleCache cache = new ZipHandleCache(4, 100);
        final var first = cache.acquire(a);
        final var second = cache.acquire(a);

        first.close();
        first.close();

        assertThat(cache.refs(a)).isEqualTo(1);
        second.close();
        assertThat(cache.refs(a)).isZero();
    }

    @Test
    @DisplayName("should not cache a file that is not a zip")
    void corruptZipIsNotCached() throws IOException {
        final Path bad = Files.writeString(dir.resolve("bad.zip"), "not a zip");
        final ZipHandleCache cache = new ZipHandleCache(4, 100);

        assertThatThrownBy(() -> cache.acquire(bad)).isInstanceOf(IOException.class);

        assertThat(cache.openFiles()).isZero();
    }
}
