package io.github.alpapad.allure.server.junit;

import io.qameta.allure.listener.ContainerLifecycleListener;
import io.qameta.allure.model.TestResultContainer;

/**
 * Offers the files of a result container to the {@link Uploader} after Allure wrote them.
 * No exception leaves this class.
 */
public final class ResultsContainerListener implements ContainerLifecycleListener {

    @Override
    public void afterContainerWrite(final TestResultContainer container) {
        try {
            Uploader.shared().offer(ResultFiles.namesOf(container));
        } catch (Throwable t) {
            // A test must never fail because of the client.
        }
    }
}
