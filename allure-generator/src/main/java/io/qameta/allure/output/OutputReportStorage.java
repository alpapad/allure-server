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

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.qameta.allure.ReportStorage;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;

/**
 * A {@link ReportStorage} that writes the {@code data/**} files of a report through a {@link ReportOutput}.
 */
public class OutputReportStorage implements ReportStorage {

    private final JsonMapper mapper = JsonMapper.builder()
            .serializationInclusion(JsonInclude.Include.NON_NULL)
            .build();

    private final ReportOutput output;

    public OutputReportStorage(final ReportOutput output) {
        this.output = output;
    }

    @Override
    public void addDataJson(final String name, final Object data) {
        try {
            output.put(name, mapper.writeValueAsBytes(data));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void addDataBinary(final String name, final byte[] data) {
        output.put(name, data);
    }

    @Override
    public void addDataFile(final String name, final Path file) {
        output.put(name, file);
    }
}
