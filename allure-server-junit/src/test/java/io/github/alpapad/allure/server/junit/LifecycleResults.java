package io.github.alpapad.allure.server.junit;

import io.qameta.allure.AllureLifecycle;
import io.qameta.allure.FileSystemResultsWriter;
import io.qameta.allure.model.Status;
import io.qameta.allure.model.TestResult;
import io.qameta.allure.model.TestResultContainer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Writes one container, one test result and two attachments with a real Allure lifecycle. The lifecycle finds
 * the two listeners of this jar through the service files, as in a real test run.
 */
final class LifecycleResults {

    private LifecycleResults() {
    }

    static void write(final Path dir, final int bigAttachmentBytes) {
        final AllureLifecycle lifecycle = new AllureLifecycle(new FileSystemResultsWriter(dir));
        final String container = UUID.randomUUID().toString();
        final String test = UUID.randomUUID().toString();
        lifecycle.startTestContainer(new TestResultContainer().setUuid(container).setName("container"));
        lifecycle.scheduleTestCase(container, new TestResult().setUuid(test).setName("test").setStatus(Status.PASSED));
        lifecycle.startTestCase(test);
        lifecycle.addAttachment("small", "text/plain", ".txt", "small".getBytes(StandardCharsets.UTF_8));
        lifecycle.addAttachment("big", "application/octet-stream", ".bin", new byte[bigAttachmentBytes]);
        lifecycle.stopTestCase(test);
        lifecycle.writeTestCase(test);
        lifecycle.stopTestContainer(container);
        lifecycle.writeTestContainer(container);
    }
}
