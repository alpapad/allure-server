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

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * The place where the files of one report are written. A writer does not know if the target is a folder
 * or a zip file.
 *
 * <p>Rules for a name: it uses {@code /}, it is relative, it is normalized, and it has no {@code ..} and
 * no backslash. {@link #checkName(String)} tests these rules.
 *
 * <p>The caller owns the output. Call {@link #commit()} when the report is complete. {@link #close()}
 * removes what is not committed, so a failed generation leaves nothing.
 */
public interface ReportOutput extends AutoCloseable {

    /**
     * Writes one file.
     *
     * @param name relative name with {@code /}
     * @param data the content
     */
    void put(String name, byte[] data);

    /**
     * Copies one file.
     *
     * @param name relative name with {@code /}
     * @param file the file to copy
     * @throws java.io.UncheckedIOException when the file is a folder or cannot be read
     */
    void put(String name, Path file);

    /** Makes the output final. */
    void commit();

    /** Removes what was written and not committed. Safe to call twice, and has no effect after commit. */
    void abort();

    /** Calls {@link #abort()}. It has no effect after {@link #commit()}. */
    @Override
    default void close() {
        abort();
    }

    /**
     * Tests the name of an entry.
     *
     * @param name the name
     * @return the same name
     * @throws ReportGenerationException when the name is empty, absolute, not normalized, or has a backslash
     */
    static String checkName(final String name) {
        if (name == null || name.isEmpty()) {
            throw new ReportGenerationException("empty resource names are forbidden");
        }
        if (name.indexOf('\\') >= 0) {
            throw new ReportGenerationException("backslash in resource names is forbidden");
        }
        final Path resource;
        try {
            resource = Paths.get(name);
        } catch (InvalidPathException e) {
            throw new ReportGenerationException("invalid resource name: " + e.getReason(), e);
        }
        if (name.startsWith("/") || resource.isAbsolute()) {
            throw new ReportGenerationException("absolute resource names are forbidden");
        }
        final Path normalized = resource.normalize();
        if (!normalized.equals(resource) || !resource.toString().equals(name)) {
            throw new ReportGenerationException("only normalized resource names are supported");
        }
        for (final Path part : resource) {
            if ("..".equals(part.toString())) {
                throw new ReportGenerationException("resource names with .. are forbidden");
            }
        }
        return name;
    }
}
