package io.github.alpapad.allure.gradle;

import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Opens or joins the run and logs the run id and the live URL. */
@UntrackedTask(because = "It calls the server")
public abstract class AllureRunOpenTask extends AbstractAllureTask {

    @TaskAction
    public void open() {
        if (!active()) {
            return;
        }
        final RunClient client = client();
        final RunClient.Result result = client == null ? null : openRun(client);
        if (result != null) {
            getLogger().lifecycle("Allure server run {} ({}), live: {}", result.runId(), result.status,
                result.liveUrl());
        }
    }
}
