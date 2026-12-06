package io.github.alpapad.allure.gradle;

import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Completes the run. The server answers 200 (completed) or 202 (completing). No file sync. */
@UntrackedTask(because = "It calls the server")
public abstract class AllureRunCompleteTask extends AbstractAllureTask {

    @TaskAction
    public void complete() {
        if (!active()) {
            return;
        }
        final RunClient client = client();
        if (client == null) {
            return;
        }
        final RunClient.Result run = openRun(client);
        if (run == null) {
            return;
        }
        final RunClient.Result result = client.complete(run.runId(), getCompleteWaitSeconds().getOrElse(120));
        if (result.ok()) {
            getLogger().lifecycle("Allure server: run {} {} ({})", run.runId(),
                result.status == 200 ? "COMPLETED" : "COMPLETING", result.text);
        } else {
            problem("complete failed: " + result);
        }
    }
}
