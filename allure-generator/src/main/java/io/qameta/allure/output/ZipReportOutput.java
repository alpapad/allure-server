/*
 *  Copyright 2016-2026 Qameta Software Inc
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
// Added by allure-server
package io.qameta.allure.output;

import io.qameta.allure.ReportGenerationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes the files of one report into one zip file.
 *
 * <p>The zip is written to {@code <target>.tmp}. {@link #commit()} closes it, forces it to the disk and moves
 * it to the final name with an atomic move. So the zip is visible under its final name only when it is
 * complete. {@link #abort()} deletes the tmp file.
 *
 * <p>Rules:
 * <ul>
 *   <li>Entries of an already-compressed type (png, jpg, jpeg, gif, webp, mp4, webm, zip, gz, compared in
 *   lower case) are STORED. All other entries are DEFLATED. A STORED entry allows a cheap HTTP Range read.</li>
 *   <li>There are no directory entries. All entries have the same time (the time of the generation).</li>
 *   <li>The name of an entry is tested with {@link ReportOutput#checkName(String)}, so a zip-slip name is
 *   never written.</li>
 *   <li>A zip cannot replace an entry. A duplicate name follows the {@link DuplicatePolicy}.</li>
 *   <li>{@code put} is synchronized, because some plugins write from a parallel stream.</li>
 *   <li>Only {@code java.util.zip} is used. The {@code jdk.zipfs} file system is not used.</li>
 * </ul>
 */
public class ZipReportOutput implements ReportOutput {

    private static final Logger LOGGER = LoggerFactory.getLogger(ZipReportOutput.class);

    private static final Set<String> STORED_EXTENSIONS =
            Set.of("png", "jpg", "jpeg", "gif", "webp", "mp4", "webm", "zip", "gz");
    private static final int BUFFER_SIZE = 64 * 1024;

    private final Path target;
    private final Path tmp;
    private final DuplicatePolicy policy;
    private final Set<String> names = new HashSet<>();
    private final FileChannel channel;
    private final ZipOutputStream zip;
    private final FileTime now = FileTime.fromMillis(System.currentTimeMillis());

    private boolean committed;
    private boolean closed;

    /**
     * @param target the final zip file. The tmp file is in the same folder.
     * @param policy what to do when a name is written twice
     */
    public ZipReportOutput(final Path target, final DuplicatePolicy policy) {
        this.target = target;
        this.policy = policy;
        this.tmp = target.resolveSibling(target.getFileName() + ".tmp");
        FileChannel opened = null;
        try {
            final Path parent = target.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            opened = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        this.channel = opened;
        this.zip = new ZipOutputStream(new BufferedOutputStream(Channels.newOutputStream(channel), BUFFER_SIZE));
    }

    @Override
    public synchronized void put(final String name, final byte[] data) {
        if (!begin(name)) {
            return;
        }
        try {
            final ZipEntry entry = entry(name);
            if (isStored(name)) {
                final CRC32 crc = new CRC32();
                crc.update(data);
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(data.length);
                entry.setCompressedSize(data.length);
                entry.setCrc(crc.getValue());
            }
            zip.putNextEntry(entry);
            zip.write(data);
            zip.closeEntry();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public synchronized void put(final String name, final Path file) {
        if (!begin(name)) {
            return;
        }
        try {
            final ZipEntry entry = entry(name);
            if (isStored(name)) {
                final long size = Files.size(file);
                final CRC32 crc = new CRC32();
                try (InputStream in = new CheckedInputStream(Files.newInputStream(file), crc)) {
                    in.transferTo(OutputStream.nullOutputStream());
                }
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(size);
                entry.setCompressedSize(size);
                entry.setCrc(crc.getValue());
            }
            zip.putNextEntry(entry);
            Files.copy(file, zip);
            zip.closeEntry();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public synchronized void commit() {
        checkOpen();
        try {
            zip.finish();
            zip.flush();
            channel.force(true);
            zip.close();
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                LOGGER.warn("Atomic move is not supported for {}, the move is not atomic", target.getFileName());
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            committed = true;
            LOGGER.info("Report zip {} committed: {} entries, {} bytes", target.getFileName(), names.size(),
                    Files.size(target));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public synchronized void abort() {
        if (committed || closed) {
            return;
        }
        closed = true;
        try {
            zip.close();
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("Zip stream of {} was not closed cleanly", tmp.getFileName(), e);
        }
        try {
            channel.close();
        } catch (IOException e) {
            LOGGER.debug("Channel of {} was not closed cleanly", tmp.getFileName(), e);
        }
        try {
            Files.deleteIfExists(tmp);
        } catch (IOException e) {
            LOGGER.warn("Cannot delete the tmp file {}", tmp.getFileName(), e);
        }
    }

    /** Tests the state and the name. Returns false when the entry must be skipped (KEEP_FIRST). */
    private boolean begin(final String name) {
        checkOpen();
        ReportOutput.checkName(name);
        if (!names.add(name)) {
            if (policy == DuplicatePolicy.THROW) {
                throw new ReportGenerationException("duplicate report entry: " + name);
            }
            LOGGER.error("Duplicate report entry {} is ignored, the first entry is kept", name);
            return false;
        }
        LOGGER.debug("Report entry {}", name);
        return true;
    }

    private void checkOpen() {
        if (committed || closed) {
            throw new IllegalStateException("The report output is already committed or aborted");
        }
    }

    private ZipEntry entry(final String name) {
        final ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.DEFLATED);
        entry.setLastModifiedTime(now);
        return entry;
    }

    private static boolean isStored(final String name) {
        final int dot = name.lastIndexOf('.');
        final int slash = name.lastIndexOf('/');
        if (dot < 0 || dot < slash) {
            return false;
        }
        return STORED_EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }
}
