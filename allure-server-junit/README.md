# allure-server-junit

A small jar that pushes each Allure result file to a run of the Allure server while the tests run.
It never fails a test and never blocks a test. When the server is down, the local `allure-results` files stay.

## How it works

The jar registers two Allure listeners with `META-INF/services`. Allure calls them after it wrote a test result
or a container file. The listeners put the names of the new files (the attachments and the JSON file) in a queue.
One daemon thread sends the files to the server:

- Small files go in a zip batch with `POST /api/run/{id}/files`.
- A file larger than `allure.server.bigFileBytes` goes alone with `PUT /api/run/{id}/files/{name}`.
- The run is opened with `POST /api/run` on the first push, unless `allure.server.runId` is set.
- At exit, the jar sends the files that are left, for at most `allure.server.flushTimeoutSeconds`.

The jar does not call `batches/{b}/done` or `complete`. The Gradle plugin or the build does this.
`allure-java-commons` is a `compileOnly` dependency: the host project supplies it.

## Properties

Each property is a system property. The environment variable has the same name in upper case, with an underscore
for each dot (for example `ALLURE_SERVER_TOKEN`). The client is off when the URL or the token is missing.

| Property | Default | Meaning |
|----------|---------|---------|
| `allure.server.url` | none | Base URL of the server |
| `allure.server.token` | none | API token. The jar sends it only in `X-API-Token` and never logs it |
| `allure.server.enabled` | `true` | Set to `false` to switch the client off |
| `allure.server.runId` | none | Join this run. Without it, the jar opens or joins a run with `path` and `externalId` |
| `allure.server.path` | none | Report path. Separate the segments with `/` or `,` |
| `allure.server.externalId` | none | Id of the CI build |
| `allure.server.batch` | none | Id of this batch. Sent as `X-Allure-Batch` |
| `allure.server.expectedBatches` | none | Number of batches of the build |
| `allure.server.live` | `true` | Open the run with a live report. The server reads it only when the run is created, so the first client that opens the run decides. Environment variable `ALLURE_SERVER_LIVE` |
| `allure.server.batchMillis` | `2000` | Time that the jar collects files for one zip |
| `allure.server.batchBytes` | `5242880` | Size at which a zip is sent |
| `allure.server.bigFileBytes` | `5242880` | Size above which a file goes alone with `PUT` |
| `allure.server.flushTimeoutSeconds` | `60` | Longest wait at exit |
| `allure.results.directory` | `allure.properties`, else `allure-results` | Results folder |

## Command line

The jar is also a command line tool: `java -jar allure-server-junit.jar <command>`. It needs Java 11 and no other
file. The commands are `watch [--stop-file F]`, `sync`, `batch-done` and `complete [--wait N]`. The options are
`--url`, `--token`, `--path`, `--external-id`, `--batch`, `--expected-batches`, `--live true|false`, `--dir` and `--fail-on-error`.
Exit code `0` is success (also for a server problem, unless `--fail-on-error`), `1` is a server problem with
`--fail-on-error`, and `2` is a usage error. Run `--help` for the list. The root README describes each command.
An example pipeline is in [docs/examples/bitbucket-pipelines.yml](../docs/examples/bitbucket-pipelines.yml).

## Reliability

- The queue holds 10000 names. When it is full, the file stays on the disk, which is the spill.
- After a failure, the jar waits 1 s, 2 s, 4 s and 8 s (with jitter). After 5 failures it waits 60 s.
- A 401, 403, 404 or 409 answer stops the client for the JVM, with one warning. A 400 or 413 answer skips the file.
- A file that changes after it was sent (new size or time) is sent again. The server keeps the last version.

## Limits

Files that the jar does not send stay in `allure-results`. This happens when the server is down, when the circuit
is open, or when the queue is full (the jar writes one warning for the first dropped file). The Gradle plugin task
`allureBatchDone` (W12) uploads every file that the state files do not list.

## State file

Each JVM writes `<resultsDir>/.allure-server-uploaded-<pid>`. A line is
`<name>\t<size>\t<lastModified>` (tab separated, time in milliseconds). The jar writes a line after the server
accepted the file. At start, the jar reads all `.allure-server-uploaded-*` files of the folder, so forks of one
batch do not send a file twice.
