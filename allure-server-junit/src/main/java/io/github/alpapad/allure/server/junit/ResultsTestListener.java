package io.github.alpapad.allure.server.junit;

import io.qameta.allure.listener.TestLifecycleListener;
import io.qameta.allure.model.TestResult;

/**
 * Offers the files of a test result to the {@link Uploader} after Allure wrote them.
 * No exception leaves this class.
 */
public final class ResultsTestListener implements TestLifecycleListener {

    @Override
    public void afterTestWrite(final TestResult result) {
        try {
            Uploader.shared().offer(ResultFiles.namesOf(result));
        } catch (Throwable t) {
            // A test must never fail because of the client.
        }
    }
}
