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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Writes the report files into a folder. It is for tests and for the single-file mode.
 *
 * <p>A file that exists is replaced (the behavior of upstream Allure). {@link #commit()} and
 * {@link #abort()} do nothing: the caller owns the folder, so {@code abort()} does not delete it.
 */
public class DirectoryReportOutput implements ReportOutput {

    private final Path root;

    /**
     * @param root the report folder. It is made when the first file is written.
     */
    public DirectoryReportOutput(final Path root) {
        this.root = root;
    }

    @Override
    public void put(final String name, final byte[] data) {
        final Path target = target(name);
        try {
            Files.write(target, data);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void put(final String name, final Path file) {
        final Path target = target(name);
        try {
            Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void commit() {
        // nothing to do: a folder has no final state
    }

    @Override
    public void abort() {
        // nothing to do: the caller owns the folder
    }

    private Path target(final String name) {
        final Path target = root.resolve(ReportOutput.checkName(name));
        try {
            Files.createDirectories(target.getParent());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return target;
    }
}
