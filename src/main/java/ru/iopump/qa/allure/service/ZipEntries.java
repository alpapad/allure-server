package ru.iopump.qa.allure.service;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.zip.ZipEntry;

/**
 * The one place that opens one entry of a zip file through a {@link ZipHandleCache}. The report store and the
 * live version store use it, so the rule exists once.
 *
 * <p>Thread safety: the class has no state.
 */
@Slf4j
final class ZipEntries {

    private ZipEntries() {
    }

    /**
     * Finds one entry of a zip file.
     *
     * @param what a short text for the log, without a path from a request
     * @return the entry, or empty when the zip file, or the entry, does not exist or the zip file is corrupt
     */
    static Optional<ZipEntryResource> open(ZipHandleCache cache, Path zip, String entryName, String what) {
        return open(cache, zip, entryName, entryName, what);
    }

    /** Same as above. The resource has {@code displayName} as its file name. */
    static Optional<ZipEntryResource> open(ZipHandleCache cache, Path zip, String entryName, String displayName,
                                           String what) {
        try (ZipHandleCache.Lease lease = cache.acquire(zip)) {
            final ZipEntry entry = lease.zip().getEntry(entryName);
            if (entry == null || entry.isDirectory()) {
                return Optional.empty();
            }
            return Optional.of(new ZipEntryResource(cache, zip, entryName, entry.getSize(), entry.getCrc(),
                lease.lastModifiedMillis(), displayName));
        } catch (NoSuchFileException e) {
            return Optional.empty();
        } catch (IOException e) {
            log.warn("{} cannot be read: {}", what, e.toString());
            log.debug("Zip read failure", e);
            return Optional.empty();
        }
    }
}
