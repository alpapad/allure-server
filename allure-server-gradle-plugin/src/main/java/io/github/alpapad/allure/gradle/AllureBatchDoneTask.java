package io.github.alpapad.allure.gradle;

import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Sends the files that the server does not have, then sends batch done. Never hides a test failure. */
@UntrackedTask(because = "It calls the server")
public abstract class AllureBatchDoneTask extends AbstractAllureTask {

    /** The watchers of the build. This task stops them before the sync. */
    @Internal
    public abstract Property<WatcherService> getWatchers();

    @TaskAction
    public void done() {
        if (getWatchers().isPresent()) {
            getWatchers().get().stopAll();
        }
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
        final String runId = run.runId();
        final ResultsSync sync = new ResultsSync(client, getResultsDir().get().getAsFile().toPath(), batchName(),
            getTemporaryDir().toPath(), getLogger()::info, message -> getLogger().warn(message));
        final int sent = sync.syncMissing(runId);
        if (sent > 0) {
            getLogger().lifecycle("Allure server: sent {} missing file(s)", sent);
        }
        final RunClient.Result done = client.batchDone(runId, batchName());
        if (done.ok()) {
            getLogger().lifecycle("Allure server: batch {} done", batchName());
        } else {
            problem("batch done failed: " + done);
        }
    }
}
