package ru.iopump.qa.allure.service;

import org.springframework.core.io.AbstractResource;

import java.io.FileNotFoundException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.zip.ZipEntry;

/**
 * One entry of a report zip file. The object holds only the metadata. It opens the zip file when
 * {@link #getInputStream()} is called, and it releases the zip file when the caller closes the stream.
 *
 * <p>The stream is the stream of the JDK. For a STORED entry its {@code skip} only moves the position, so
 * an HTTP Range request does not read the skipped bytes. Do not wrap the stream in a buffer.
 *
 * <p>Thread safety: the object is immutable. Each call of {@link #getInputStream()} gives a new stream.
 */
public final class ZipEntryResource extends AbstractResource {

    private final ZipHandleCache cache;
    private final Path zip;
    private final String entryName;
    private final long size;
    private final long crc;
    private final long zipMtime;
    private final String displayName;

    ZipEntryResource(ZipHandleCache cache, Path zip, String entryName, long size, long crc, long zipMtime) {
        this(cache, zip, entryName, size, crc, zipMtime, entryName);
    }

    /**
     * Same as the other constructor, but {@link #getFilename()} comes from {@code displayName}. The content type of
     * a response comes from the file name, so a caller that serves an entry under another name gives that name.
     */
    ZipEntryResource(ZipHandleCache cache, Path zip, String entryName, long size, long crc, long zipMtime,
                     String displayName) {
        this.displayName = displayName;
        this.cache = cache;
        this.zip = zip;
        this.entryName = entryName;
        this.size = size;
        this.crc = crc;
        this.zipMtime = zipMtime;
    }

    @Override
    public boolean exists() {
        return true;
    }

    @Override
    public boolean isReadable() {
        return true;
    }

    @Override
    public boolean isOpen() {
        return false;
    }

    @Override
    public boolean isFile() {
        return false;
    }

    @Override
    public long contentLength() {
        return size;
    }

    @Override
    public long lastModified() {
        return zipMtime;
    }

    @Override
    public String getFilename() {
        return displayName.substring(displayName.lastIndexOf('/') + 1);
    }

    @Override
    public String getDescription() {
        return "report entry [" + entryName + "]";
    }

    /** The value for the {@code ETag} header, without quotes. It changes when the zip file or the entry changes. */
    public String etag() {
        return Long.toHexString(crc) + "-" + size + "-" + zipMtime;
    }

    @Override
    public InputStream getInputStream() throws IOException {
        final ZipHandleCache.Lease lease = cache.acquire(zip);
        try {
            final ZipEntry entry = lease.zip().getEntry(entryName);
            if (entry == null || entry.isDirectory()) {
                throw new FileNotFoundException(getDescription() + " does not exist");
            }
            final InputStream in = lease.zip().getInputStream(entry);
            return new FilterInputStream(in) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        lease.close();
                    }
                }
            };
        } catch (IOException | RuntimeException e) {
            lease.close();
            throw e;
        }
    }
}
