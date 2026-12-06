package io.github.alpapad.allure.server.junit;

import io.qameta.allure.model.Attachment;
import io.qameta.allure.model.ExecutableItem;
import io.qameta.allure.model.FixtureResult;
import io.qameta.allure.model.StepResult;
import io.qameta.allure.model.TestResult;
import io.qameta.allure.model.TestResultContainer;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Finds the names of the files that Allure wrote for a result or a container: the attachments first, then the
 * JSON file. The names follow {@code FileSystemResultsWriter}.
 */
final class ResultFiles {

    private ResultFiles() {
    }

    static List<String> namesOf(final TestResult result) {
        final Set<String> names = new LinkedHashSet<>();
        collect(result, names);
        names.add(result.getUuid() + "-result.json");
        return new ArrayList<>(names);
    }

    static List<String> namesOf(final TestResultContainer container) {
        final Set<String> names = new LinkedHashSet<>();
        addAll(container.getBefores(), names);
        addAll(container.getAfters(), names);
        names.add(container.getUuid() + "-container.json");
        return new ArrayList<>(names);
    }

    private static void addAll(final List<FixtureResult> fixtures, final Set<String> names) {
        if (fixtures == null) {
            return;
        }
        for (FixtureResult fixture : fixtures) {
            collect(fixture, names);
        }
    }

    private static void collect(final ExecutableItem item, final Set<String> names) {
        if (item == null) {
            return;
        }
        if (item.getAttachments() != null) {
            for (Attachment attachment : item.getAttachments()) {
                if (attachment != null && attachment.getSource() != null) {
                    names.add(attachment.getSource());
                }
            }
        }
        if (item.getSteps() != null) {
            for (StepResult step : item.getSteps()) {
                collect(step, names);
            }
        }
    }
}
