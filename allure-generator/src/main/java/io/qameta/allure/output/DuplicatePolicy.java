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

/** What a {@link ZipReportOutput} does when a name is written twice. */
public enum DuplicatePolicy {
    /** Throw a {@code ReportGenerationException}. Tests use this. */
    THROW,
    /** Keep the first entry, log an error and ignore the new one. The server uses this. */
    KEEP_FIRST
}
