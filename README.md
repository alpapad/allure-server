Allure Portal (Allure Report Server)
=================================
![Build / Test / Check](https://github.com/kochetkov-ma/allure-server/workflows/Build%20/%20Test%20/%20Check/badge.svg?branch=master)
![License](https://img.shields.io/github/license/kochetkov-ma/allure-server)
![Latest release](https://img.shields.io/github/v/release/kochetkov-ma/allure-server)

![Static Badge](https://img.shields.io/badge/java-25-brightgreen)
![Static Badge](https://img.shields.io/badge/gradle-9.4.1-brightgreen)
![Static Badge](https://img.shields.io/badge/Spring%20Boot-3-green)

![Docker Image Version](https://img.shields.io/docker/v/kochetkovma/allure-server?label=DockerHub&link=https%3A%2F%2Fhub.docker.com%2Fr%2Fkochetkovma%2Fallure-server)
![Docker Pulls](https://img.shields.io/docker/pulls/kochetkovma/allure-server?link=https%3A%2F%2Fhub.docker.com%2Fr%2Fkochetkovma%2Fallure-server)

[Security policy](https://github.com/kochetkov-ma/allure-server/blob/master/SECURITY.md) | [Contributing](https://github.com/kochetkov-ma/allure-server/blob/master/CONTRIBUTING.md) | [Code of conduct](https://github.com/kochetkov-ma/allure-server/blob/master/CODE_OF_CONDUCT.md)

## About

https://allurereport.org/docs

Allure server for store / aggregate / manage Allure results and generate / manage Allure Reports.

The server ingests **Allure 2** input only. Upload `allure-results` produced by an Allure 2
adapter; Allure 1 (`allure-results` in the XML format) and Allure 3 input are not supported.

There is simple API with Swagger(OpenAPI) Description.

Just use Spring Boot Jar from Release Page.

A server-rendered Web UI is available since v2.0.0.

## Get Started

### Docker

There is a docker image on Docker Hub: [allure-server](https://hub.docker.com/r/kochetkovma/allure-server)

```shell
mkdir -p allure-server-store ext
chown -R 1000:1000 allure-server-store ext

docker run -d --name allure-server \
  -p 8080:8080 \
  -v "$PWD/allure-server-store:/allure:rw" \
  -v "$PWD/ext:/ext:rw" \
  kochetkovma/allure-server:3.0.1
```

The container runs as non-root uid/gid `1000` (`Dockerfile:35`, `Dockerfile:48`), so a host bind
mount must be owned by `1000:1000` before the first start, otherwise the container cannot write.
Named volumes need no `chown`.

`/allure` is the working directory and holds all application data: the H2 database file, the
unpacked results and the generated reports. `/ext` is optional and holds external plugin jars
(`-Dloader.path=/ext`).

Images are also published to GitHub Container Registry (GHCR) at
`ghcr.io/kochetkov-ma/allure-server`: release tags (e.g. `:latest` and the version
tag) are pushed by the release workflow, and a separate image is built and pushed
for every branch push.

The native image (GraalVM, `Dockerfile.native`, linux/amd64 and linux/arm64) of this fork is at
`ghcr.io/alpapad/allure-server`. The workflow `native-release.yml` builds it on each push to `spring-boot-4` and
`incremental-runs`, with the tags `<git describe>-native` (for example `3.0.1-37-gf6bc035-native`),
`native-<branch>` and `native`. A `native-vX.Y.Z` tag gives `X.Y.Z-native` and a GitHub Release with the binaries.

```shell
docker run -p 8080:8080 ghcr.io/alpapad/allure-server:native
```

### Kubernetes

Use the Helm chart in **[.helm/allure-server/](https://github.com/kochetkov-ma/allure-server/blob/master/.helm/allure-server/README.md)**:

```shell
helm upgrade --install allure-server .helm/allure-server -f my-values.yaml
```

`image.tag` in `values.yaml` is empty and falls back to the chart `appVersion`
(`.helm/allure-server/values.yaml:7`, `.helm/allure-server/Chart.yaml`). Set `image.tag` to pin an
explicit release. The startup, liveness and readiness probes hit `/actuator/health`
(`.helm/allure-server/templates/deployment.yaml:44-61`), which is permitted before authentication
in every auth mode.

The shipped `values.yaml` still carries the maintainer's own deployment as an example, so override
these before installing anywhere else:

- `ingress.hosts[].name` and `ingress.tls[].hosts` - placeholders `allure-server.example.com` and `example.com`.
- `ingress.tls[].secretName` and `ingress.annotations."cert-manager.io/cluster-issuer"` - `letsencrypt-prod`.
- `env.SPRING_DATASOURCE_URL` - a Yandex Cloud PostgreSQL JDBC URL.
- `pvc.spec.storageClassName` - `yc-network-hdd`.
- `databaseCrt.crt.sourcePath` - points at the sample `crt/CA-SAMPLE.pem`; set `databaseCrt.enabled: false` if you do not need a database CA certificate.

Database credentials come from a Kubernetes secret you create yourself in the target namespace.
`secret.name` is commented out in `values.yaml`, so the chart falls back to the hardcoded default
`allure-server-env-var-secret` and always renders `secretKeyRef` entries for the keys listed under
`secret.keys` (`SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`). Create a secret with
that exact name and those keys before installing, or the pod stays in `CreateContainerConfigError`.
Uncomment `secret.name` to point at a differently named secret.

### Jar

Get the latest release [Releases](https://github.com/kochetkov-ma/allure-server/releases)   
Download `allure-server.jar`  
Update your jre(jdk) up to [Java 25](https://adoptium.net/temurin/releases/?version=25)  
Execute command `java -jar allure-server.jar`

Data is written relative to the working directory (`./allure/db`, `./allure/results/`,
`./allure/reports/`), so run the jar from the directory you want to keep. External plugin jars are
picked up with `java -Dloader.path=/ext -jar allure-server.jar`.

Go to `http://localhost:8080` - the root path `/` redirects to the Web UI at `/app/reports`.
The OpenAPI (Swagger UI) is available at `http://localhost:8080/swagger-ui.html`.

### Authentication and Access Control

Authentication is **always on** and backed by the database. There is no switch to
run the server with security disabled.

#### Users and roles

Three roles exist:

- `GUEST` — read-only fallback used for anonymous visitors (no login).
- `USER` — can upload results and generate / delete reports.
- `ADMIN` — everything, plus user and settings management.

#### Default credentials and the first login

On first boot the server seeds one main administrator with the username `admin` and the password
`admin`, and marks that password as temporary. Login is HTTP Basic; there is no login form. The
browser prompts for credentials on any protected page, and `/app/signin` exists as an explicit
trigger: it is `authenticated()` in the security chain, so an unauthenticated request to it returns
`401` with `WWW-Authenticate: Basic realm="Allure Server"` and an authenticated one redirects to
`/app/reports`.

While the password is still temporary, two things happen that are worth knowing before you start:

Every `/app/**` request made with `admin`/`admin` returns `302` to `/app/profile/password?forced=true`.
That is the profile page, not `/app/admin/users`. `/app/admin/users` manages other accounts and is
itself redirected until the rotation is done. The rotation page itself returns `200`, so the redirect
terminates there rather than looping.

Requests to `/api/**` made with `admin`/`admin` return `403`, not `200`. `ApiTempPasswordGuardFilter`
rejects any Basic or session principal whose password is still temporary, with the message
`Password rotation required before API access`. So the seeded credential works for the web UI and is
refused by the REST API until it is changed. `X-API-Token` requests are exempt from that guard.

Rotate the password by posting the `/app/profile/password` form with the CSRF token and the
`currentPassword`, `newPassword` and `confirmPassword` fields. The new password must be at least 8
characters (`PasswordChangeService.MIN_PASSWORD_LENGTH`) and must match its confirmation. A
successful post redirects to `/app/reports`. After that the old password returns `401` everywhere and
the new one works on `/app/**`, `/app/admin/users` and `/api/**`. A wrong password is `401` at every
stage, so authentication failures and the temporary-password block are distinguishable by status code.

Manage every other account at `/app/admin/users`. The seed values come from `BASIC_AUTH_USERNAME` and
`BASIC_AUTH_PASSWORD` (`src/main/resources/application.yaml:57-58`); set them before the first start
to seed something else. Once the administrator row exists the database is authoritative and changing
those variables has no effect.

This is self-hosted software. Changing the default credentials is the operator's responsibility.

#### Read access, guest mode and the require-api-auth toggle

By default (`app.security.require-api-auth=false`) the server is open and
guest-readable: `/api/**` and the generated report content under `/allure/**` are
reachable anonymously through the read-only `GUEST` fallback. An admin can flip the
runtime **require API auth** toggle at `/app/admin/settings` to require an
authenticated, non-guest principal for those paths. This toggle is
runtime-authoritative — its value lives in the database, and
`app.security.require-api-auth` only seeds the initial value on first startup.

Mutations (upload, generate, delete, token minting, password change) always
require an authenticated, non-guest user, regardless of the toggle.

#### API tokens

REST clients authenticate with a personal API token instead of a password. Mint
and revoke tokens on the Profile page at `/app/profile`. The plaintext token value
is shown **exactly once** at creation — copy it immediately. The number of active
tokens per user is capped per role.

Send the token in the `X-API-Token` header (no `Bearer` prefix):

```shell
curl -H "X-API-Token: <token>" 'http://localhost:8080/api/report'
```

Add this header to any REST call below when `require-api-auth` is enabled;
otherwise the request returns `401 Unauthorized`.

#### OAuth2

Optional OAuth2 login with Google, switched on by `app.security.enable-oauth2` (default `false`).
See the OAuth2 feature section below.

#### Legacy basic.auth.enable (deprecated)

`basic.auth.enable` is **deprecated but still honored**. When set to `true` it
restores the legacy "lock everything" behavior: every request except public static
assets requires authentication, including `/api/**` and `/allure/**`, regardless of
the require-api-auth toggle. Prefer the runtime toggle above and leave this flag
`false`.

### Upload results or use [GitHub Actions](#github-actions)

Only allure2 supported  
Make some allure results and create `zip` archive with these results, for example `allure-results.zip` in your root dir

```shell
curl -X POST 'http://localhost:8080/api/result' \
-H  "accept: */*" \
-H  "X-API-Token: <token>" \
-H  "Content-Type: multipart/form-data" \
-F "allureResults=@allure-results.zip;type=application/x-zip-compressed"
```

Response:

```json
{
    "fileName": "allure-results.zip",
    "uuid": "1037f8be-68fb-4756-98b6-779637aa4670"
}
```

Save `uuid`  
Don't forget specify form item Content type as `application/zip`. Server works with `zip` archives only!

### Generate report

For generate new report execute `POST` request with `json` body:

```shell
curl --location --request POST 'http://localhost:8080/api/report' \
--header 'X-API-Token: <token>' \
--header 'Content-Type: application/json' \
--data-raw '{
  "reportSpec": {
    "path": [
      "master",
      "666"
    ],
    "executorInfo": {
      "buildName": "#666"
    }
  },
  "results": [
    "1037f8be-68fb-4756-98b6-779637aa4670"
  ],
  "deleteResults": false
}'
```

Response:

```json
{
    "uuid": "c994654d-6d6a-433c-b8e3-90c77d0e8163",
    "path": "master/666",
    "url": "http://localhost:8080/allure/reports/c994654d-6d6a-433c-b8e3-90c77d0e8163/",
    "latest": "http://localhost:8080/reports/master/666"
}
```

Memorize `url`

> A ready report that you upload (`POST /api/report/{reportPath}`) writes no history rows, so it adds no point to the
> trend. Only reports that the server generates from results write history.

> :warning: **Generated Reports, and their History are grouping by `path` key. This key means something like `project` or `job` or `branch`. The latest report with the same `path` will be active**: It is not a real path - it's a logical path. The same situation with `path` column in the Web UI!

### Incremental runs (live report)

A run lets a CI build push result files while the tests run. The server shows a live report during the build and
makes one final report at the end.

#### What a run is

- A run is identified by `(path, externalId)`. `path` is the report path (for example `e2e/main`). `externalId` is
  the id of the CI build. A second open with the same pair joins the same run.
- A build can have many batches (parallel CI steps). Each batch can push files with the header `X-Allure-Batch`.
- The live report is at `/allure/runs/{runId}/`. A banner on the page shows the counts and a reload button.
  The server renders the live report only when a viewer asks for it.
  In incremental mode (the default) a live version holds only the report JSON. The attachments come from the run
  storage. A request for an attachment or a test case of a deleted live version is served from the newest version.
  The final report is built in full at completion.
- A run ends in one of three ways: all expected batches are done, an explicit `complete` call, or an idle timeout
  (1 hour without a call). The final report is a normal report, and it adds one point to the trend.
- A file push to a COMPLETED or FAILED run re-opens it. The next completion makes a new report.

#### API

Each `/api/run/**` call needs the header `X-API-Token` with the token of a USER or ADMIN. A session, Basic auth or a
guest gets 401.

| Method and path | Purpose |
|---|---|
| `POST /api/run` | Open or join a run. 201 for a new run, 200 for a joined run |
| `GET /api/run/{runId}` | Status of a run |
| `GET /api/run?path=&externalId=&status=` | List or look up runs |
| `PUT /api/run/{runId}/files/{name}` | Push one file (raw body). Re-opens a finished run |
| `POST /api/run/{runId}/files` | Push many files: multipart parts `file`, or one part `archive` (zip) |
| `POST /api/run/{runId}/batches/{batchId}/done` | Batch done |
| `POST /api/run/{runId}/complete?waitSeconds=0` | Complete. 202 while running, 200 when done |
| `POST /api/run/{runId}/abort` | Discard the run |

A file name must match `^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$`. A batch id must match `[A-Za-z0-9_-]{1,64}`.

```shell
# open or join (the answer has "runId")
curl -X POST 'http://localhost:8080/api/run' -H 'X-API-Token: <token>' -H 'Content-Type: application/json' \
  -d '{"path":["e2e","main"],"externalId":"build-42","batch":"0","expectedBatches":2}'

# push one file
curl -X PUT "http://localhost:8080/api/run/$RUN_ID/files/$UUID-result.json" -H 'X-API-Token: <token>' \
  -H 'X-Allure-Batch: 0' -H 'Content-Type: application/octet-stream' --data-binary @allure-results/$UUID-result.json

# batch done
curl -X POST "http://localhost:8080/api/run/$RUN_ID/batches/0/done" -H 'X-API-Token: <token>'

# complete and wait up to 120 s for the report
curl -X POST "http://localhost:8080/api/run/$RUN_ID/complete?waitSeconds=120" -H 'X-API-Token: <token>'
```

#### Client jar `allure-server-junit`

The jar registers Allure listeners and pushes each result file while the tests run. It never fails a test.
The jar is `io.github.alpapad:allure-server-junit` in the public Maven repository of this project (see the next
section). You can also build it with `./gradlew :allure-server-junit:jar`. The settings are in
[allure-server-junit/README.md](allure-server-junit/README.md).

#### Gradle plugin

The plugin id is `io.github.alpapad.allure-server`. The plugin and the client jar
`io.github.alpapad:allure-server-junit` are in a public Maven repository on GitHub Pages:
`https://alpapad.github.io/allure-server/maven`. You need no account and no token. The workflow
`publish-maven.yml` adds a version on each push to `spring-boot-4` and `incremental-runs` (the version is the
`git describe` value without "v", for example `3.0.1-37-gf6bc035`) and on each `vX.Y.Z` tag. The page
https://alpapad.github.io/allure-server/ shows the newest version.

The plugin adds the client jar to the tests, so the project also needs the repository:

```groovy
// settings.gradle
pluginManagement {
    repositories {
        maven { url = uri('https://alpapad.github.io/allure-server/maven') }
        gradlePluginPortal()
    }
}
```

```groovy
// build.gradle
plugins {
    id 'io.github.alpapad.allure-server' version '<version>'
}

repositories {
    mavenCentral()
    maven { url = uri('https://alpapad.github.io/allure-server/maven') }
}

allureServer {
    serverUrl = 'https://allure.example.com'   // default: env ALLURE_SERVER_URL
    token = providers.environmentVariable('ALLURE_SERVER_TOKEN')
    reportPath = ['e2e', 'main']
    externalId = '42'                          // default: BITBUCKET_BUILD_NUMBER, GITHUB_RUN_ID or CI_PIPELINE_ID
    batch = '0'                                // default: BITBUCKET_PARALLEL_STEP, else 0
    expectedBatches = 2                        // default: BITBUCKET_PARALLEL_STEP_COUNT
    live = true                                // default true (env ALLURE_SERVER_LIVE): open the run with a live report
    testTasks = ['journeyCheck']               // default: empty = all Test tasks; a name that matches no task is ignored
    resultsDir = layout.buildDirectory.dir('allure-results')
    // mode = io.github.alpapad.allure.gradle.AllureServerExtension.Mode.WATCHER  // default LISTENER; WATCHER is for tests that do not use JUnit
    failOnError = false                        // default false: a server problem never fails the build
    addClient = true                           // default true
    // clientNotation = 'com.example:allure-server-junit:1.0'
    completeWaitSeconds = 120                  // default 120
}
```

The plugin does nothing until the server URL, the token and the external id are all set. In `LISTENER` mode the token
reaches the test JVMs in the environment variable `ALLURE_SERVER_TOKEN`. The tasks (group `allure server`) are
`allureRunOpen`, `allureBatchDone` and `allureRunComplete`. Each `Test` task is finalized by `allureBatchDone`, which
sends the missing files and batch done, also after a failed test. With `testTasks` set, the plugin handles only the
`Test` tasks in the list (no argument, no finalizer, no hook for the others). `live` is read by the server only when
the run is created, so the first client that opens the run decides. Run `allureRunComplete` in the last CI step.

#### Command line tool (watcher)

For a CI job that cannot use JUnit or Gradle, the client jar is also a command line tool. It needs Java 11 or newer
and no other file: `java -jar allure-server-junit.jar <command>`.

| Command | What it does |
|---|---|
| `watch [--stop-file F]` | Sends files while they are written. Stops when `F` exists, or on SIGTERM. Then it sends all files that are left |
| `sync` | Sends every file of the results folder |
| `batch-done` | `sync`, then batch done for this batch |
| `complete [--wait N]` | Completes the run and waits up to `N` seconds (default 120). Prints the status and the report URL. The server cuts the wait to `allure.run.max-wait-seconds` (default 120); after that the answer is 202 and the report is still being built |

Options (default in brackets): `--url` (env `ALLURE_SERVER_URL`), `--token` (env `ALLURE_SERVER_TOKEN`),
`--path` (required, for example `e2e/main`), `--external-id` (env `BITBUCKET_BUILD_NUMBER`, `GITHUB_RUN_ID` or
`CI_PIPELINE_ID`), `--batch` (env `BITBUCKET_PARALLEL_STEP`, else `0`), `--expected-batches`
(env `BITBUCKET_PARALLEL_STEP_COUNT`), `--live true|false` (env `ALLURE_SERVER_LIVE`, default `true`),
`--dir` (`allure-results`), `--fail-on-error`. An option wins over the
environment.

Exit codes: `0` for success, and also for a server problem, so a CI step does not fail because of the report
server. `1` for a server problem, only with `--fail-on-error`. `2` for a usage error (a missing URL, token, path or
external id, an unknown option).

A complete example with parallel batches and a final complete step is in
[docs/examples/bitbucket-pipelines.yml](docs/examples/bitbucket-pipelines.yml).

#### Live report settings

| Property | Env var | Type | Default | Description |
|---|---|---|---|---|
| `allure.run.live.min-interval-seconds` | `ALLURE_RUN_LIVE_MIN_INTERVAL_SECONDS` | int | `30` | Shortest time between two live renders of one run |
| `allure.run.live.viewer-window-seconds` | `ALLURE_RUN_LIVE_VIEWER_WINDOW_SECONDS` | int | `120` | A run is rendered only when a viewer asked in this window |
| `allure.run.live.mode` | `ALLURE_RUN_LIVE_MODE` | `incremental` \| `full` | `incremental` | `incremental`: a live version holds only the report JSON and the attachments come from the run storage. `full`: each live version has a copy of each attachment |
| `allure.run.live.keep-versions` | `ALLURE_RUN_LIVE_KEEP_VERSIONS` | int | `2` | Number of newest live versions that always stay |
| `allure.run.live.keep-minutes` | `ALLURE_RUN_LIVE_KEEP_MINUTES` | int | `15` | Incremental mode only: an older live version is deleted only after this time, so a viewer on an old version keeps its report. The full mode deletes by count only (`keep-versions`) |
| `allure.run.idle-timeout-minutes` | `ALLURE_RUN_IDLE_TIMEOUT_MINUTES` | int | `60` | A run with no call for this time completes by itself |
| `allure.run.keep-failed-days` | `ALLURE_RUN_KEEP_FAILED_DAYS` | int | `7` | Days that a FAILED run stays before it expires |
| `allure.run.keep-files-after-complete-days` | `ALLURE_RUN_KEEP_FILES_AFTER_COMPLETE_DAYS` | int | `1` | Days that the result files of a COMPLETED run stay. A later push re-opens the run and needs them |
| `allure.run.row-retention-days` | `ALLURE_RUN_ROW_RETENTION_DAYS` | int | `90` | Days that the row of a finished run stays |

Client settings for the live report:

| System property (jar) | Env var | CLI option | Plugin property | Default | Description |
|---|---|---|---|---|---|
| `allure.server.live` | `ALLURE_SERVER_LIVE` | `--live` | `live` | `true` | Open the run with a live report. `false` sends no `live` field. The server reads it only when the run is created |
| none | none | none | `testTasks` | empty (all `Test` tasks) | Names of the `Test` tasks that the plugin handles |

#### Notes

- A token on a command line (`--token`) is visible in the process list. Use the environment variable
  `ALLURE_SERVER_TOKEN` from a secured CI variable.
- The result files stay in the results folder. No tool deletes them.

### Access to generated reports

After generating you can access the latest report by `http://localhost:8080/allure/reports/master/666/index.html`

You may get all reports

```shell
curl --location --request GET 'http://localhost:8080/api/report'
```

Or by path as branch name `master`

```shell
curl --location --request GET 'http://localhost:8080/api/report?path=master'
```

You may get all uploaded results:

```shell
curl --location --request GET 'http://localhost:8080/api/result'
```

You can clear all results or reports:

```shell
curl --location --request DELETE 'http://localhost:8080/api/result'
curl --location --request DELETE 'http://localhost:8080/api/report'
```

Or clear reports older than date (in epoch seconds):

```shell
curl --location --request DELETE 'http://localhost:8080/api/report?seconds=1604693740'
```

### Cleanup features (since 1.10.0)

Once per day the scheduler started and remove old reports with age better then `allure.clean.ageDays`.

Besides, if specified `allure.clean.paths` items with fields `path` and `ageDays`
all reports with path = `allure.clean.paths[].path` will be removed based on separate max age
from `allure.clean.paths[].ageDays`

**_Example:_**

```yaml
allure:
  clean:
    dryRun: false
    time: "00:00"
    ageDays: 90
    paths:
      - path: "manual_uploaded"
        ageDays: 30
      - path: "service/production-job"
        ageDays: 10
```

- Report with path=`test` and age=`100d` will be removed at today MIDNIGHT
- Report with path=`test` and age=`99d` will **NOT** be removed at today MIDNIGHT
- Report with path=`manual_uploaded` and age=`30d` will be removed at today MIDNIGHT
- Report with path=`manual_uploaded` and age=`29d` will **NOT** be removed at today MIDNIGHT
- Report with path=`service/production-job` and age=`10d` will be removed at today MIDNIGHT
- Report with path=`service/production-job` and age=`9d` will **NOT** be removed at today MIDNIGHT

### OAuth2 feature (since 2.12.0)
OAuth2 login with Google. It is off by default. There is no Spring profile: set these environment variables,
in the JVM images and in the native image:

```bash
APP_SECURITY_ENABLE_OAUTH2=true
OAUTH2_GOOGLE_ALLURE_CLIENT_ID=<client id>.apps.googleusercontent.com
OAUTH2_GOOGLE_ALLURE_CLIENT_SECRET=<secret>
```

For example in `values.yaml` (Helm):
```yaml
env:
    APP_SECURITY_ENABLE_OAUTH2: "true"
    OAUTH2_GOOGLE_ALLURE_CLIENT_ID: <client id>
    OAUTH2_GOOGLE_ALLURE_CLIENT_SECRET: <secret>
```

The same keys in `application.yaml`:
```yaml
app:
  security:
    enable-oauth2: true
    oauth2:
      google:
        client-id: ${OAUTH2_GOOGLE_ALLURE_CLIENT_ID:}
        client-secret: ${OAUTH2_GOOGLE_ALLURE_CLIENT_SECRET:}
```

- When OAuth2 login is enabled, the client id and the secret are required: the start fails without them.
- `OAuth2LoginConfiguration` always creates the client registration bean and reads these values when the server
  starts. So the native image, where Spring fixes profiles and conditions at build time, has the login too.
- Register the redirect URI `https://<your host>/login/oauth2/code/google`.
- On the first start with OAuth2 login, `/api/**` and `/allure/**` are closed to anonymous callers, unless you set
  `APP_SECURITY_REQUIRE_API_AUTH` yourself.
- With OAuth2 login, every page also needs a login: `APP_SECURITY_REQUIRE_LOGIN` follows `APP_SECURITY_ENABLE_OAUTH2`.
  A browser without a login goes to the login page: Google, or username and password for the local accounts. Set `APP_SECURITY_REQUIRE_LOGIN=false` to keep the guest pages.

OAuth2 login has no user provisioning. Every Google account that may sign in (a verified email, of
`OAUTH2_GOOGLE_ALLOWED_DOMAIN` when it is set) is a signed-in non-guest user and gets the full non-admin surface:
`/api/**`, `/allure/**` and `/app/**` mutations. Admin pages stay restricted to admin users. Set the allowed domain,
or use a Google Workspace-internal client, to limit the login to the audience you intend to grant access to.

### Youtrack Integration (since 2.13.6) `new ⚡`

Enable in `application.yaml`
```yaml
tms:
  enabled: true # switched to true | Default: false
  host: youtrack.com # set youtrack HOST - NOT URL - Just hostname | Default: tms.localhost
  api-base-url: https://${tms.host}/api # optional - set youtrack API URL or use default | Default: https://${tms.host}/api
  token: "my-token" # set youtrack token generated in Profile | Default: "" (reads TMS_TOKEN)
  issue-key-pattern: "[A-Za-z]+-\\d+" # optional - set issue key pattern | Default: "[A-Za-z]+-\\d+"
  dry-run: false # optional - dry run mode. Set true for testing and watch AllureServer Logs | Default: false
```

OR in `docker-compose.yaml`
```yaml
    environment:
      TMS_ENABLED: 'true'
      TMS_HOST: youtrack.com
      TMS_TOKEN: '<token-here>'
      TMS_DRY_RUN: 'false'
```

- Add Link to TMS issue to yor scenario
```java
@Issue("KEY-666")
void test() {}
```

or
```java
@Link(value = "KEY-777", url = "https://youtrack.com/KEY-777")
void test() {}
```
- Generate Report
- Open Report in Browser
- Open scenario `test` go to link `KEY-666` and click on `KEY-666`
- In comments you will se statistics

  | **Scenario** | ❌ `Failed`                                 | ✅ `Passed`                                 |
  |--------------|--------------------------------------------|--------------------------------------------|
  | Scenario 1   | **2** times [`latest` on 01.01.2024](link) | **3** times [`latest` on 01.01.2024](link) |
  | Scenario 5    | **6** times [`latest` on 01.01.2023](link) | **7** times [`latest` on 01.01.2023](link) |

- this comment with statistics will be updated on every report generation
- your TOKEN should have permission: read issue comments, read/add/update issue comments  

### Custom Report Label/Logo and Title (since 2.13.6) `new ⚡`

Enable in `application.yaml`
```yaml
allure:
    title: "Monnett Reporting"
    # FROM URL: https://avatars.githubusercontent.com/u/16944358?v=4
    # FROM FILE: file:/images/logo.png
    logo: "https://avatars.githubusercontent.com/u/16944358?v=4" # or file:/images/logo.png
```

OR in `docker-compose.yaml`
```yaml
    environment:
        ALLURE_LOGO: "https://avatars.githubusercontent.com/u/16944358?v=4"
        ALLURE_TITLE: "Monnett Reporting"
```
> For using image from file you should put it into the container by volume
> 
> For using image from URL your should provide access to Company Network ot Internet from container

### Plugin System for Java Developers (since 2.13.6) `new ⚡` `beta`
Use `Java 25`
1. Create interface in your project in package `ru.iopump.qa.allure.helper.plugin`. It has to be exactly the same as in [AllureServerPlugin.java](src%2Fmain%2Fjava%2Fru%2Fiopump%2Fqa%2Fallure%2Fhelper%2Fplugin%2FAllureServerPlugin.java)
    ```java
    package ru.iopump.qa.allure.helper.plugin;
    
    import io.qameta.allure.core.LaunchResults;
    import org.springframework.beans.factory.BeanFactory;
    import ru.iopump.qa.allure.properties.AllureProperties;
    import ru.iopump.qa.allure.properties.TmsProperties;
    
    import java.nio.file.Path;
    import java.util.Collection;
    
    public interface AllureServerPlugin {
        void onGenerationStart(Collection<Path> resultsDirectories, Context context);
        void onGenerationFinish(Path reportDirectory, Collection<LaunchResults> launchResults, Context context);
        String getName();
        default boolean isEnabled(Context context) {
            return true;
        }
        interface Context {
            AllureProperties getAllureProperties();
            TmsProperties tmsProperties();
            BeanFactory beanFactory();
            String getReportUrl();
        }
    }
    ```
2. Crate your plugin like:
   - [LogoPlugin.java](src%2Fmain%2Fjava%2Fru%2Fiopump%2Fqa%2Fallure%2Fhelper%2Fplugin%2FLogoPlugin.java)
   - [YouTrackPlugin.java](src%2Fmain%2Fjava%2Fru%2Fiopump%2Fqa%2Fallure%2Fhelper%2Fplugin%2FYouTrackPlugin.java)
3. Create `FAT JAR` with all deps. Try to get rid of external deps if possible
4. Put your jar to container by volume to `/ext` folder
5. Run the server
6. Check logs. There is your plugin in message after plugins discovery and loading:
  ```
    [ALLURE SERVER CONFIGURATION] Allure server plugins loaded: [class ru.iopump.qa.allure.helper.plugin.LogoPlugin:Logo Plugin, class ru.iopump.qa.allure.helper.plugin.YouTrackPlugin:YouTrack integration]
  ```

### Jira Integration (since 2.14.0) `coming soon`

### Plugin API in MavenCentral with proper Documentation (since 2.14.0) `coming soon`

### Custom HTTP Hooks (since 2.15.0) `coming soon`

### Production: PostgreSQL and Google OAuth2 (environment variables only)

No file changes are needed. Set these variables on the JVM image (`Dockerfile` or `Dockerfile.aot`):

```bash
# Database: the server takes the Hibernate dialect from the URL
SPRING_DATASOURCE_URL=jdbc:postgresql://db.internal:5432/allure
SPRING_DATASOURCE_USERNAME=allure
SPRING_DATASOURCE_PASSWORD=<secret>

# First administrator: read on the first start only (empty database). Do not keep admin/admin.
BASIC_AUTH_USERNAME=admin
BASIC_AUTH_PASSWORD=<secret>

# Google OAuth2 login. When it is enabled, both values are required: the start fails without them.
APP_SECURITY_ENABLE_OAUTH2=true
OAUTH2_GOOGLE_ALLURE_CLIENT_ID=<client id>.apps.googleusercontent.com
OAUTH2_GOOGLE_ALLURE_CLIENT_SECRET=<secret>
OAUTH2_GOOGLE_ALLOWED_DOMAIN=example.com   # only verified accounts of this Workspace domain

# Optional
ALLURE_SERVER_BASE_URL=https://reports.example.com   # absolute links in generated reports
```

- In the Google Cloud console, register the redirect URI `https://<your host>/login/oauth2/code/google`.
- Behind a TLS proxy the server builds that URI from `X-Forwarded-Proto` and `X-Forwarded-Host`
  (`server.forward-headers-strategy: native`, trusted from private and loopback addresses only). If your proxy
  has a public address, set `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES` to a regular expression for its address.
- With OAuth2 on, every page needs a login (`APP_SECURITY_REQUIRE_LOGIN`, default: the value of
  `APP_SECURITY_ENABLE_OAUTH2`). A browser without a login goes to the login page: Google, or username and password for the local accounts. Set it to `false` to keep the guest pages.
- Set `OAUTH2_GOOGLE_ALLOWED_DOMAIN=<your Workspace domain>`: only verified accounts of that domain can sign in.
  Without it, any Google account that completes the login gets the non-admin surface (upload, delete, API). An
  "Internal" OAuth consent screen (Google Workspace) also limits the login to your organisation.
- The same variables work in the JVM images and in the native image (`Dockerfile.native`). The application
  has no Spring profiles: the OAuth2 beans always exist and read these variables when the server starts.

### Settings reference

> Since version `1.2.0` all reports manage with Database and have unic uuids.

> Since version `1.10.0` there are new options for Cleanup,
> but also some old options have been renamed to integrate with the Spring Boot @ConfigurationProperties approach. And also the yaml format is used

Every setting below is a Spring property, so it can be given as an environment variable, a JVM
system property (`-Dallure.date-format=...`) or a key in `application.yaml`. The env var column is
the Spring relaxed-binding form: uppercase, dots and dashes become underscores
([external config docs](https://docs.spring.io/spring-boot/reference/features/external-config.html)).
Defaults are the ones shipped in `src/main/resources/application.yaml`.

#### Runtime

| Property | Env var | Type | Default | Description |
|---|---|---|---|---|
| `server.port` | `PORT` | int | `8080` | HTTP port the server listens on. The container HEALTHCHECK does not use it |
| `management.server.port` | `MANAGEMENT_SERVER_PORT` | int | `9090` | Port of the actuator (`/actuator/health`), apart from the public port. The container HEALTHCHECK and the Helm probes use it. Do not publish it. In the native image keep it different from `server.port` |
| - | `JAVA_OPTS` | string | `-Xms256m -Xmx2048m` | JVM options used by the container entrypoint (`Dockerfile:51`). Not a Spring property |
| `server.forward-headers-strategy` | `SERVER_FORWARD_HEADERS_STRATEGY` | string | `native` | Honour `X-Forwarded-Proto/-Host/-For` from a reverse proxy at a private or loopback address. Needed behind a TLS proxy for correct OAuth2 redirect URIs. `none` turns it off |

#### Storage and report generation

| Property | Env var | Type | Default | Description |
|---|---|---|---|---|
| `allure.results-dir` | `ALLURE_RESULTS_DIR` | string | `allure/results/` | Directory holding unpacked uploaded results |
| `allure.reports.dir` | `ALLURE_REPORTS_DIR` | string | `allure/reports/` | Directory holding generated reports |
| `allure.reports.path` | `ALLURE_REPORTS_PATH` | string | `reports/` | URL path segment reports are served under |
| `allure.reports.history-level` | `ALLURE_REPORTS_HISTORY_LEVEL` | int | `20` | Number of previous runs kept in report history |
| `allure.reports.stable-uids` | `ALLURE_REPORTS_STABLE_UIDS` | boolean | `false` | Make the uids of tests and attachments from the result uuid and the file name. Two reports of the same results then have the same uids. Allure 1, JUnit, xUnit and TRX results keep random uids |
| `allure.history.keep-builds` | `ALLURE_HISTORY_KEEP_BUILDS` | int | `50` | Builds kept for each `path` in the history of the database (trend and test history). The report shows the last 20 |
| `allure.date-format` | `ALLURE_DATE_FORMAT` | string | `yy/MM/dd HH:mm:ss` | Timestamp format in listings and the Web UI |
| `allure.server-base-url` | `ALLURE_SERVER_BASE_URL` | string | empty | Absolute base URL used in generated links. Set it when the server sits behind a proxy. Keep the trailing `/`. Empty = infer from the request |
| `allure.title` | `ALLURE_TITLE` | string | `Monnett Reporting` | Page/browser title |
| `allure.logo` | `ALLURE_LOGO` | string | empty | Logo resource. Accepts an `https://` URL or `file:/images/logo.png` inside the container |

#### Incremental runs

The settings of the run API and of the live report are in the table "Live report settings" in the section
"Incremental runs (live report)".

#### Upload limits

| Property | Env var | Type | Default | Description |
|---|---|---|---|---|
| `spring.servlet.multipart.max-file-size` | `SPRING_SERVLET_MULTIPART_MAX_FILE_SIZE` | size | `100MB` | Max size of the compressed upload |
| `spring.servlet.multipart.max-request-size` | `SPRING_SERVLET_MULTIPART_MAX_REQUEST_SIZE` | size | `100MB` | Max size of the whole compressed request |
| `allure.upload.max-uncompressed-bytes` | `ALLURE_UPLOAD_MAX_UNCOMPRESSED_BYTES` | long | `4294967296` (4 GiB) | Cumulative decompressed size allowed per archive. Zip-bomb guard: multipart limits cap only the compressed body |
| `allure.upload.max-entries` | `ALLURE_UPLOAD_MAX_ENTRIES` | long | `100000` | Max number of entries in one results archive |

#### Scheduled cleanup

| Property | Env var | Type | Default | Description |
|---|---|---|---|---|
| `allure.clean.dry-run` | `ALLURE_CLEAN_DRY_RUN` | boolean | `false` | `true` logs what would be deleted and deletes nothing |
| `allure.clean.time` | `ALLURE_CLEAN_TIME` | `HH[:mm][:ss]` | `00:00` | Daily run time, server local time |
| `allure.clean.age-days` | `ALLURE_CLEAN_AGE_DAYS` | int | `14` | Global retention in days, excluding paths listed below |
| `allure.clean.paths[0].path` | `ALLURE_CLEAN_PATHS_0_PATH` | string | `manual_uploaded` | Report path with its own retention |
| `allure.clean.paths[0].age-days` | `ALLURE_CLEAN_PATHS_0_AGE_DAYS` | int | `7` | Retention for that path |

#### Authentication

| Property | Env var | Type | Default | Description |
|---|---|---|---|---|
| `basic.auth.username` | `BASIC_AUTH_USERNAME` | string | `admin` | Username used to seed the main administrator on first startup only. Afterwards edit users at `/app/admin/users` |
| `basic.auth.password` | `BASIC_AUTH_PASSWORD` | string | `admin` | Password used to seed the main administrator on first startup only. Left at the default, the first login is forced to change it |
| `basic.auth.enable` | `BASIC_AUTH_ENABLE` | boolean | `false` | **DEPRECATED**, still honored. `true` = legacy lockdown: every request needs authentication, including `/api/**` and `/allure/**`, ignoring the require-api-auth toggle |
| `app.security.require-api-auth` | `APP_SECURITY_REQUIRE_API_AUTH` | boolean | value of `app.security.enable-oauth2` | First-start seed for the `/api/**` and `/allure/**` gate. The runtime value lives in the database, flip it at `/app/admin/settings`. `false` = guest-readable |
| `app.security.enable-oauth2` | `APP_SECURITY_ENABLE_OAUTH2` | boolean | `false` | Enable OAuth2 login with Google. Needs the two credentials below |
| `app.security.require-login` | `APP_SECURITY_REQUIRE_LOGIN` | boolean | value of `app.security.enable-oauth2` | Every page, report and API call needs a signed-in user (no guest pages). Only the static files, `/actuator/health` and the login flow stay public. Read at start, not stored in the database |

API tokens are minted per user at `/app/profile` and sent in the `X-API-Token` header. There is no
environment variable for them.

#### OAuth2

| Property | Env var | Type | Default | Description |
|---|---|---|---|---|
| `app.security.oauth2.google.client-id` | `OAUTH2_GOOGLE_ALLURE_CLIENT_ID` | string | empty | Google OAuth2 client id. Required when `app.security.enable-oauth2` is `true`: the start fails without it |
| `app.security.oauth2.google.client-secret` | `OAUTH2_GOOGLE_ALLURE_CLIENT_SECRET` | string | empty | Google OAuth2 client secret. Required when OAuth2 login is enabled |
| `app.security.oauth2.google.allowed-domain` | `OAUTH2_GOOGLE_ALLOWED_DOMAIN` | string | empty | Google Workspace domain that may sign in, for example `example.com` (the `hd` claim of the ID token). Empty: any Google account. The email must always be verified |

When `app.security.enable-oauth2` is `true` and `app.security.require-api-auth` is not set, the first start
seeds `require-api-auth: true`. The provider is Google, with fixed endpoints (no OpenID discovery at start).

#### Database

| Property | Env var | Type | Default | Description |
|---|---|---|---|---|
| `spring.datasource.url` | `SPRING_DATASOURCE_URL` | string | `jdbc:h2:file:./allure/db;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH` | JDBC URL. The H2 file is created on first startup. PostgreSQL is supported. For H2 the URL must have `MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE`, or the start stops. Flyway makes the schema and starts on an empty database only. `spring.jpa.hibernate.ddl-auto` is `validate`. An old database that `ddl-auto: update` made is not supported |
| `spring.datasource.username` | `SPRING_DATASOURCE_USERNAME` | string | `sa` | Database user |
| `spring.datasource.password` | `SPRING_DATASOURCE_PASSWORD` | string | empty | Database password |
| `spring.jpa.database` | `SPRING_JPA_DATABASE` | string | from the URL | Hibernate dialect selector. The server sets it from `spring.datasource.url` (`postgresql` or `h2`). Set it only to override |

#### YouTrack TMS integration

| Property | Env var | Type | Default | Description |
|---|---|---|---|---|
| `tms.enabled` | `TMS_ENABLED` | boolean | `false` | Master switch for the YouTrack plugin |
| `tms.host` | `TMS_HOST` | string | `tms.localhost` | YouTrack hostname only, no scheme |
| `tms.api-base-url` | `TMS_API_BASE_URL` | string | `https://${tms.host}/api` | YouTrack REST API base URL |
| `tms.project` | `TMS_PROJECT` | string | unset | YouTrack project short name |
| `tms.token` | `TMS_TOKEN` | string | empty | YouTrack permanent token. Keep it out of version control |
| `tms.issue-key-pattern` | `TMS_ISSUE_KEY_PATTERN` | regex | `[A-Za-z]+-\d+` | Pattern matching issue keys found in a report |
| `tms.dry-run` | `TMS_DRY_RUN` | boolean | `false` | `true` resolves issues but never writes back |

#### Logging

See the [Logging](#logging) section.

> You can mount external jars to `/ext` folder in the container, and they will be available in app classpath.  
> For example you may add new jdbc drivers

```shell
    volumes:
      - ./ext:/ext:rw
```

### Docker compose

Two compose files ship with the repository. Both declare a `build:` block, which compiles the bootJar
from this source tree and stamps it with the `APP_VERSION` build arg; keep that arg in lockstep with
the image tag, or delete the `build:` block to run the published image instead. Both mount `./allure-server-store`
at `/allure`, which must be owned by uid/gid `1000` on the host before the first start.

[docker-compose-h2.yml](https://github.com/kochetkov-ma/allure-server/blob/master/docker-compose-h2.yml) - single container, file-based H2 database:

```yaml
services:
  allure-server:
    build:
      context: .
      args:
        APP_VERSION: "3.0.1"
    image: kochetkovma/allure-server:3.0.1
    ports:
      - "8080:8080"
    volumes:
      - ./allure-server-store:/allure:rw
      - ./ext:/ext:rw
    restart: unless-stopped
    environment:
      JAVA_OPTS: "-Xms256m -Xmx2048m"
```

Run it with `docker compose -f docker-compose-h2.yml up --build`. The file also carries every other
setting as a commented-out line with its default value, so it doubles as a configuration checklist.

[docker-compose.yml](https://github.com/kochetkov-ma/allure-server/blob/master/docker-compose.yml) - application plus a PostgreSQL database. The database
wiring is the only difference from the H2 file:

```yaml
services:
  allure-server:
    build:
      context: .
      args:
        APP_VERSION: "3.0.1"
    image: kochetkovma/allure-server:3.0.1
    ports:
      - "8080:8080"
    volumes:
      - ./allure-server-store:/allure:rw
      - ./ext:/ext:rw
    restart: unless-stopped
    depends_on:
      - postgres
    environment:
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/allure
      SPRING_DATASOURCE_USERNAME: postgres
      SPRING_DATASOURCE_PASSWORD: postgres
      JAVA_OPTS: "-Xms256m -Xmx2048m"

  postgres:
    image: postgres:16.15-alpine
    environment:
      POSTGRES_USER: postgres
      POSTGRES_PASSWORD: postgres
      POSTGRES_DB: allure
    ports:
      - "5432:5432"
    volumes:
      - ./allure-server-store-db:/var/lib/postgresql/data:rw
    restart: unless-stopped
```

Run it with `docker compose up --build`. The `postgres`/`postgres` credentials are a local
development value; change them for any shared deployment, and drop the `5432:5432` port mapping,
which exists only for local inspection.

Use Helm Chart for Kubernetes from **[.helm/allure-server/README.md](https://github.com/kochetkov-ma/allure-server/blob/master/.helm/allure-server/README.md)**

### Upgrading from 2.x

`/api/report` and `/api/result` are unchanged. No endpoint was removed and no request or
response field was renamed. Six things behave differently, and one of them, HTTP Basic
credentials on `/api/**`, breaks a 2.x client that would otherwise need no edits.

**The Vaadin UI at `/ui/*` is gone.** It is replaced by a server-rendered UI at `/app/*`.
Old bookmarks are redirected: `/ui` and `/ui/` go to `/app/reports`, `/ui/results` to
`/app/results`, `/ui/about` to `/app/about`, `/ui/swagger` to the Swagger UI. `/` now goes
to `/app/reports` instead of `/ui`.

**Error responses are now RFC 7807 `application/problem+json`.** The body carries `type`,
`title`, `status`, `detail` and `instance`, plus an `errors` map for validation failures.
Two upload error paths that returned HTTP 500 in 2.13.9 now return 400: a wrong
`Content-Type` or a filename not ending in `.zip` on `POST /api/result`, and the same two
checks on `POST /api/report/{reportPath}`. In 2.13.9 both threw an unhandled
`IllegalArgumentException`; they are now explicit 400s. `DELETE /api/result/{uuid}` on a
uuid that does not exist moves the same way, from 500 to 404: 2.13.9 ran
`FileUtils.sizeOfDirectory` on a missing directory and let the resulting
`UncheckedIOException` escape, 3.0.0 checks first and raises 404. Clients that treated 500
as retryable should stop retrying these. This is deliberate and there is no opt-out.

```
HTTP/1.1 400 Bad Request
Content-Type: application/problem+json

{"type":"about:blank","title":"Bad Request","status":400,
 "detail":"File must have '.zip' extension but was 'results.tar'",
 "instance":"/api/result"}
```

**`POST /api/report` now validates `reportSpec`, which 2.13.9 never did.** The field names,
types and JSON are unchanged. In 2.13.9 `reportSpec` carried `@NotNull` but no `@Valid`, so
bean validation never descended into `ReportSpec` and its constraints never ran. 3.0.0 adds
the `@Valid` cascade, so three payloads that 2.13.9 accepted now return 400. A blank `path`
segment is the reachable one: `{"path":[""]}` was accepted by 2.13.9 and generated a report,
and it now fails the blank-segment check. That is exactly the shape an unresolved CI variable
expands to, because pipelines commonly build `path` from environment variables that can be
empty, so check that every segment you send is non-blank before upgrading. A `path` longer
than 32 segments is also new, from a `@Size(max = 32)` that was unbounded in 2.13.9. An empty
`path` array is the third, now that the declared `@NotEmpty` actually runs. The `results` list
is not a concern: its per-element UUID pattern was already enforced in 2.13.9.

**HTTP Basic credentials sent to `/api/**` are now evaluated, and can be rejected.** This is
the one change that breaks a working 2.x call. In 2.13.9 the Basic filter was registered only
when `basic.auth.enable=true`, and that property defaulted to `false`, so an `Authorization:
Basic` header on `/api/**` was ignored and the request was served anonymously with 200. In
3.0.0 Basic is always registered, so the header is evaluated even on a route that is
otherwise open. Only callers that send Basic credentials are affected. A call that sends no
credentials behaves exactly as it did in 2.x and still returns 200.

Two outcomes replace that 200. `-u admin:admin` returns 403: the administrator password is
flagged temporary while it is still the shipped default, whatever route supplied it, and a
temporary-password principal is blocked on the stateless API surface. `-u admin:` with any
other value returns 401, because failed Basic authentication invokes the entry point before
the permitted route is reached. Worst affected is a 2.13.9 deployment that ran with
`basic.auth.enable=true` and the default password: that combination authenticated on 2.x and
returns 403 on 3.0.0. Either drop the `Authorization` header from the call, which restores the
anonymous 200, or set a non-default `BASIC_AUTH_PASSWORD` before the first boot and update the
client to send the new value. Keeping `admin`/`admin` is not an option, because that value is
flagged temporary however it is supplied. Setting `BASIC_AUTH_PASSWORD` after the first boot
has no effect on an existing installation; there the password is rotated at
`/app/profile/password`.

**`basic.auth.password` only seeds the administrator row on first boot.** Users now live in
the database. On the first startup an administrator is created from `basic.auth.username`
and `basic.auth.password`; after that the database is authoritative and changing the
property has no effect. Change the password at `/app/profile/password` or through
`/app/admin/users`. If the password is still the shipped default `admin`, the first login
is forced to rotate it. `basic.auth.enable=true` still locks the whole surface, including
`/api/**`, exactly as in 2.x, but it is deprecated; prefer the runtime "require API auth"
toggle at `/app/admin/settings`.

`tms.token` no longer defaults to the literal `my-token`. It now defaults to empty and
reads `TMS_TOKEN`, so a YouTrack integration that relied on the shipped placeholder must
supply a real token.

**An uploaded ready report writes no history rows.** A report that you upload with `POST /api/report/{reportPath}`
is shown as it is and adds no point to the trend. Only reports that the server generates from results write history.

The full endpoint-by-endpoint compatibility matrix is in [docs/COMPATIBILITY.md](https://github.com/kochetkov-ma/allure-server/blob/master/docs/COMPATIBILITY.md).

### GitHub Actions

Thx [Xotabu4](https://github.com/Xotabu4)

There is external GitHub Action to sent and generate Allure
Reports: [send-to-allure-server-action](https://github.com/Xotabu4/send-to-allure-server-action)

```
Compresses allure-results, sends to kochetkov-ma/allure-server , and triggers allure report generation on it. Result of this action - is URL to generated report.

Works for any test project languages (java, .net, js/ts, python, etc), for any testing frameworks (junit, pytest, cucumber, mocha, jest ...) that has allure reporter configured.
```

Example:

```
    - name: Send Results and Generate Allure Report
      uses: Xotabu4/send-to-allure-server-action@1
      # always() needed because we want report for failed tests as well
      if: ${{ always() }}
      with:
        allure-server-url: 'http://my-allure-server.com:5001/'
```

![alt text](https://raw.githubusercontent.com/kochetkov-ma/allure-server/master/docs/img/github-action.png)

### Web UI

Allure Server provides a server-rendered Web UI (htmx + JTE + Alpine.js + Tailwind CSS) to
administer reports and results.  
By default the Web UI is available under `/app` and the root path `/` redirects to `/app/reports`.  
Example: `http://localhost:8080/app/reports`  
The Web UI exposes the same operations as the REST API: upload, list, filter, sort,
generate and delete reports / results.

![Reports page](https://raw.githubusercontent.com/kochetkov-ma/allure-server/master/docs/img/reports-dark.png)

The UI is organized into a few pages:

- **Reports** (`/app/reports`) — list, filter, sort, generate and delete reports.
- **Results** (`/app/results`) — upload allure-results archives and manage uploaded results.
- **Profile** (`/app/profile`) — change your password and mint / revoke API tokens.
- **Admin** (`/app/admin`) — manage users (`/app/admin/users`) and flip the require-api-auth setting (`/app/admin/settings`); admin-only.

![Results page](https://raw.githubusercontent.com/kochetkov-ma/allure-server/master/docs/img/results-light.png)

> :warning: **Generated Reports, and their History are grouping by `path` key. This key means something like `project` or `job` or `branch`. The latest report with the same `path` will be active**: It is not a real path - it's a logical path. The same situation with `path` column in the Web UI!

### Logging

Logging properties are located in [application.yaml](src/main/resources/application.yaml)

```yaml
logging:
  level:
    root: INFO
    org.springframework: INFO
    org.springframework.core: WARN
    org.springframework.beans.factory.support: WARN
    ru.iopump.qa.allure: INFO # Allure Server Logs
    ru.iopump.qa.allure.api: DEBUG
```

You may override it by Environment Variables, for example enable `DEBUG` for allure server:
```shell
    export LOGGING_LEVEL_RU_IOPUMP_QA_ALLURE=DEBUG
```

Or switch all logs to `DEBUG`:
```shell
    export LOGGING_LEVEL_ROOT=DEBUG
```

## Goals
See [milestones](https://github.com/kochetkov-ma/allure-server/milestones)

---

More from the author: [BrewPage](https://brewpage.app) — free instant hosting for HTML, Markdown and files · [Yasna](https://yasna.bot) — a personal AI assistant for work and family in Telegram and MAX
