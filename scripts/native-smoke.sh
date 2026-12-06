#!/usr/bin/env bash
# Smoke test of the run feature of allure-server: runs, live reports, final reports, zip reports, history, restart.
#
# Two forms:
#   native-smoke.sh [--cli-jar PATH] [--keep] <image> h2|postgres
#       Starts its own containers (server, and PostgreSQL for "postgres") and removes them at the end.
#   native-smoke.sh [--cli-jar PATH] --url http://host:port [--restart-cmd "<command>"]
#       Tests a server that already runs (JVM server or tracing-agent run). It starts and stops nothing.
#       The restart check runs only when --restart-cmd is given. The command must restart the server on the same
#       store and the same URL.
#
# Needs: bash, curl, zip, java (11 or newer, for the CLI jar), docker (own-container form).
# The server must have the main administrator password in SMOKE_ADMIN_PASSWORD (default: smoke-admin-secret).
# The own-container form sets it. The default password "admin" forces a password change and does not work here.
# The CLI jar comes from --cli-jar, or from ALLURE_CLI_JAR, or from allure-server-junit/build/libs.
#
# Exit codes: 0 all checks passed, 1 a check failed, 2 usage error or missing tool.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CLI_JAR="${ALLURE_CLI_JAR:-$ROOT/allure-server-junit/build/libs/allure-server-junit.jar}"
ADMIN_PASSWORD="${SMOKE_ADMIN_PASSWORD:-smoke-admin-secret}"
PREFIX="allure-smoke-$$"
SERVER="$PREFIX-server"
PG="$PREFIX-pg"
NET="$PREFIX"
VOL_DATA="$PREFIX-data"
VOL_PG="$PREFIX-pg"
PG_IMAGE="postgres:17-alpine"
REPORT_PATH="smoke/native"
FORBIDDEN_LOG='ERROR|MissingReflection|MissingRegistration|Flyway.*failed|Exception in thread'

IMAGE=""
DB=""
BASE=""
RESTART_CMD=""
KEEP=0
OWN=0
WORK=""
TOKEN=""
STARTED=$SECONDS

usage() {
    sed -n '2,/^$/p' "$0" | sed 's/^# \{0,1\}//'
}

die_usage() {
    echo "native-smoke: $*" >&2
    echo "Run with --help to see the usage." >&2
    exit 2
}

while [ $# -gt 0 ]; do
    case "$1" in
        --help|-h) usage; exit 0 ;;
        --cli-jar) [ $# -ge 2 ] || die_usage "--cli-jar needs a value"; CLI_JAR="$2"; shift 2 ;;
        --url) [ $# -ge 2 ] || die_usage "--url needs a value"; BASE="${2%/}"; shift 2 ;;
        --restart-cmd) [ $# -ge 2 ] || die_usage "--restart-cmd needs a value"; RESTART_CMD="$2"; shift 2 ;;
        --keep) KEEP=1; shift ;;
        -*) die_usage "unknown option: $1" ;;
        *)
            if [ -z "$IMAGE" ]; then IMAGE="$1"; elif [ -z "$DB" ]; then DB="$1"; else die_usage "too many arguments"; fi
            shift ;;
    esac
done

if [ -n "$BASE" ]; then
    [ -z "$IMAGE" ] || die_usage "give an image or --url, not both"
else
    [ -n "$IMAGE" ] && [ -n "$DB" ] || die_usage "give <image> h2|postgres, or --url"
    case "$DB" in h2|postgres) ;; *) die_usage "the database must be h2 or postgres" ;; esac
    OWN=1
fi

for tool in curl zip java; do
    command -v "$tool" >/dev/null 2>&1 || { echo "native-smoke: missing tool: $tool" >&2; exit 2; }
done
if [ "$OWN" = 1 ]; then
    command -v docker >/dev/null 2>&1 || { echo "native-smoke: missing tool: docker" >&2; exit 2; }
    docker image inspect "$IMAGE" >/dev/null 2>&1 || { echo "native-smoke: image not found: $IMAGE" >&2; exit 2; }
fi
[ -f "$CLI_JAR" ] || { echo "native-smoke: CLI jar not found: $CLI_JAR (run ./gradlew :allure-server-junit:jar)" >&2; exit 2; }

WORK="$(mktemp -d)"

cleanup() {
    local code=$?
    set +e
    trap - EXIT INT TERM
    if [ "$OWN" = 1 ]; then
        if [ "$code" -ne 0 ] && docker container inspect "$SERVER" >/dev/null 2>&1; then
            echo "--- last 80 lines of the server log ---" >&2
            docker logs --tail 80 "$SERVER" >&2 2>&1
        fi
        if [ "$KEEP" = 1 ]; then
            echo "native-smoke: --keep is set. Left: containers $SERVER $PG, volumes $VOL_DATA $VOL_PG, network $NET, folder $WORK" >&2
            exit "$code"
        fi
        docker rm -f "$SERVER" "$PG" >/dev/null 2>&1
        docker volume rm "$VOL_DATA" "$VOL_PG" >/dev/null 2>&1
        docker network rm "$NET" >/dev/null 2>&1
    fi
    rm -rf "$WORK"
    exit "$code"
}
trap 'exit 130' INT
trap 'exit 143' TERM
trap cleanup EXIT

# ---- helpers ----

ok() {
    echo "OK $1 ($((SECONDS - CHECK_START)) s)"
}

CHECK_START=$SECONDS
begin() {
    CHECK_START=$SECONDS
}

fail() {
    echo "FAIL $1: $2" >&2
    exit 1
}

short() {
    head -c 400 | tr '\n' ' '
}

# wait_for <description> <limit-seconds> <command...>: polls every second, fails with the last output.
wait_for() {
    local description="$1" limit="$2" out="" end
    shift 2
    end=$((SECONDS + limit))
    while true; do
        if out="$("$@" 2>&1)"; then
            return 0
        fi
        if [ "$SECONDS" -ge "$end" ]; then
            fail "$description" "not ready after $limit s. Last output: $(printf '%s' "$out" | short)"
        fi
        sleep 1
    done
}

# code <url> [curl options]: prints the HTTP status. -L is not used unless given.
code() {
    local url="$1"
    shift
    curl -s -o /dev/null -w '%{http_code}' --max-time 60 "$@" "$url" || true
}

# get <url> <file> [curl options]: writes the body to the file and prints the HTTP status.
get() {
    local url="$1" file="$2"
    shift 2
    curl -s -o "$file" -w '%{http_code}' --max-time 60 "$@" "$url" || true
}

api() {
    curl -s --max-time 180 -H "X-API-Token: $TOKEN" "$@"
}

# expect_code <check> <url> <expected> [curl options]
expect_code() {
    local name="$1" url="$2" expected="$3" got
    shift 3
    got="$(code "$url" "$@")"
    [ "$got" = "$expected" ] || fail "$name" "$url answered $got, expected $expected"
}

# json_field <file> <name>: the first string or number value of the field.
json_field() {
    sed -n "s/.*\"$2\" *: *\"\{0,1\}\([^\",}]*\)\"\{0,1\}.*/\1/p" "$1" | head -1
}

health_up() {
    curl -s --max-time 5 "$BASE/actuator/health" | grep -q '"UP"'
}

mapped_url() {
    local port
    port="$(docker port "$SERVER" 8080 | head -1 | sed 's/.*://')"
    [ -n "$port" ] || return 1
    BASE="http://127.0.0.1:$port"
}

# ---- own containers ----

start_own() {
    local env_args=(-e "BASIC_AUTH_PASSWORD=$ADMIN_PASSWORD")
    docker network create "$NET" >/dev/null
    docker volume create "$VOL_DATA" >/dev/null
    if [ "$DB" = postgres ]; then
        docker volume create "$VOL_PG" >/dev/null
        docker run -d --name "$PG" --network "$NET" -v "$VOL_PG:/var/lib/postgresql/data" \
            -e POSTGRES_DB=allure -e POSTGRES_PASSWORD=postgres "$PG_IMAGE" >/dev/null
        wait_for "PostgreSQL ready" 60 docker exec "$PG" pg_isready -U postgres -d allure
        env_args+=(-e "SPRING_DATASOURCE_URL=jdbc:postgresql://$PG:5432/allure"
                   -e "SPRING_DATASOURCE_USERNAME=postgres" -e "SPRING_DATASOURCE_PASSWORD=postgres"
                   -e "SPRING_JPA_DATABASE=postgresql")
    fi
    docker run -d --name "$SERVER" --network "$NET" -p 127.0.0.1::8080 -v "$VOL_DATA:/allure" \
        "${env_args[@]}" "$IMAGE" >/dev/null
    mapped_url || fail "start" "no host port for the server container"
}

check_log_clean() {
    local from="$1" bad
    bad="$(docker logs "$SERVER" 2>&1 | tail -n "+$from" | grep -E "$FORBIDDEN_LOG" \
        | head -5 || true)"
    [ -z "$bad" ] || fail "$2" "the server log has: $(printf '%s' "$bad" | short)"
}

# ---- fixture ----

make_fixture() {
    local d
    ATTACH_SOURCE="smoke-attachment-$$.bin"
    for d in b0 b1; do
        mkdir -p "$WORK/$d"
    done
    head -c 65536 < <(seq 1 14000) > "$WORK/b0/$ATTACH_SOURCE"
    ATTACH_FILE="$WORK/b0/$ATTACH_SOURCE"
    write_result b0 00000000-0000-4000-8000-000000000001 smoke-h-1 testOne passed "$ATTACH_SOURCE"
    write_result b0 00000000-0000-4000-8000-000000000002 smoke-h-2 testTwo passed ""
    write_result b1 00000000-0000-4000-8000-000000000003 smoke-h-3 testThree passed ""
    write_result b1 00000000-0000-4000-8000-000000000004 smoke-h-4 testFour failed ""
    printf 'Browser=native\nStand=smoke\n' > "$WORK/b0/environment.properties"
}

# write_result <dir> <uuid> <historyId> <name> <status> <attachment-source or empty>
write_result() {
    local steps=""
    if [ -n "$6" ]; then
        steps=",\"steps\":[{\"name\":\"step\",\"status\":\"$5\",\"stage\":\"finished\",\"start\":1700000000001,\"stop\":1700000000005,\"attachments\":[{\"name\":\"data\",\"source\":\"$6\",\"type\":\"application/octet-stream\"}]}]"
    fi
    printf '{"uuid":"%s","historyId":"%s","fullName":"smoke.%s","name":"%s","status":"%s","stage":"finished","start":1700000000000,"stop":1700000000010%s}' \
        "$2" "$3" "$4" "$4" "$5" "$steps" > "$WORK/$1/$2-result.json"
}

# fixture_copy <tag>: a copy of b0 and b1 for one run. The CLI writes a state file into the results folder and
# does not send a file again, so each run needs its own folders.
fixture_copy() {
    mkdir -p "$WORK/$1"
    cp -R "$WORK/b0" "$WORK/$1/b0"
    cp -R "$WORK/b1" "$WORK/$1/b1"
}

# cli <command> [options]: the CLI of allure-server-junit. The token goes only in the environment.
cli() {
    local command="$1"
    shift
    ALLURE_SERVER_TOKEN="$TOKEN" java -jar "$CLI_JAR" "$command" --url "$BASE" --path "$REPORT_PATH" \
        --fail-on-error "$@"
}

run_id_of() {
    local file="$WORK/run-list.json"
    api -o "$file" "$BASE/api/run?externalId=$1"
    json_field "$file" runId
}

run_status() {
    local file="$WORK/run-$1.json"
    api -o "$file" "$BASE/api/run/$1"
    json_field "$file" status
}

summary_total() {
    sed -n 's/.*"total" *: *\([0-9]*\).*/\1/p' "$1" | head -1
}

# ---- checks ----

make_fixture
fixture_copy r1
fixture_copy r2
fixture_copy r3
EXT1="smoke-1-$$"
EXT2="smoke-2-$$"
EXT3="smoke-3-$$"

# 1. Start
begin
if [ "$OWN" = 1 ]; then
    start_own
    wait_for "server health" 90 health_up
    docker logs "$SERVER" 2>&1 | grep -q 'Started' || fail "start" "the log has no 'Started'"
    check_log_clean 1 "start"
    ok "start ($DB, $IMAGE)"
else
    wait_for "server health" 90 health_up
    ok "start (url $BASE)"
fi

# 2. Token
begin
JAR="$WORK/cookies.txt"
CSRF="$(curl -s --max-time 30 -c "$JAR" -u "admin:$ADMIN_PASSWORD" "$BASE/app/profile" \
    | sed -n 's/.*<meta name="_csrf" content="\([^"]*\)".*/\1/p' | head -1)"
[ -n "$CSRF" ] || fail "token" "no CSRF token in /app/profile (wrong admin password, or a forced password change?)"
status="$(curl -s -o /dev/null -w '%{http_code}' --max-time 30 -b "$JAR" -c "$JAR" -u "admin:$ADMIN_PASSWORD" \
    -X POST --data-urlencode "_csrf=$CSRF" --data-urlencode "name=smoke-$$" --data "expiration=DAYS_7" \
    "$BASE/app/profile/tokens")"
[ "$status" = 302 ] || fail "token" "POST /app/profile/tokens answered $status, expected 302"
TOKEN="$(curl -s --max-time 30 -b "$JAR" -c "$JAR" -u "admin:$ADMIN_PASSWORD" "$BASE/app/profile" \
    | sed -n 's/.*id="just-created-token"[^>]*value="\([^"]*\)".*/\1/p' | head -1)"
[ -n "$TOKEN" ] || fail "token" "no plain token on /app/profile after the create"
rm -f "$JAR"
ok "token"

# 3. Live run, batch 0. The CLI cannot set live, so curl opens the run first and the CLI joins it.
begin
body="$WORK/open.json"
status="$(api -o "$body" -w '%{http_code}' -X POST -H 'Content-Type: application/json' \
    -d "{\"path\":[\"smoke\",\"native\"],\"externalId\":\"$EXT1\",\"batch\":\"0\",\"expectedBatches\":2,\"live\":true}" \
    "$BASE/api/run")"
[ "$status" = 201 ] || fail "live run" "POST /api/run answered $status: $(short < "$body")"
RUN1="$(json_field "$body" runId)"
[ -n "$RUN1" ] || fail "live run" "no runId in $(short < "$body")"
cli sync --external-id "$EXT1" --batch 0 --expected-batches 2 --dir "$WORK/r1/b0" >/dev/null \
    || fail "live run" "CLI sync of b0 failed"
cli batch-done --external-id "$EXT1" --batch 0 --expected-batches 2 --dir "$WORK/r1/b0" >/dev/null \
    || fail "live run" "CLI batch-done of b0 failed"
[ "$(run_id_of "$EXT1")" = "$RUN1" ] || fail "live run" "GET /api/run?externalId does not give the run $RUN1"
live_page() {
    local page="$WORK/live.html" got
    got="$(get "$BASE/allure/runs/$RUN1/" "$page" -L)"
    [ "$got" = 200 ] || { echo "status $got"; return 1; }
    ! grep -qi 'rendering' "$page" || { echo "still rendering"; return 1; }
}
wait_for "live page of run $RUN1" 30 live_page
grep -q '<html' "$WORK/live.html" || fail "live run" "the live page is not HTML"
get "$BASE/allure/runs/$RUN1/version.json" "$WORK/version.json" >/dev/null
VERSION="$(json_field "$WORK/version.json" version)"
[ "${VERSION:-0}" -ge 1 ] 2>/dev/null || fail "live run" "version.json has no version of 1 or more: $(short < "$WORK/version.json")"
expect_code "live run" "$BASE/allure/runs/$RUN1/v$VERSION/widgets/summary.json" 200
expect_code "live run" "$BASE/allure/runs/$RUN1/v$VERSION/data/live-run.json" 200
[ "$(run_status "$RUN1")" = OPEN ] || fail "live run" "the run status is not OPEN: $(short < "$WORK/run-$RUN1.json")"
ok "live run, batch 0 (version $VERSION)"

# 4. Live run, batch 1, complete
begin
cli sync --external-id "$EXT1" --batch 1 --expected-batches 2 --dir "$WORK/r1/b1" >/dev/null \
    || fail "complete" "CLI sync of b1 failed"
cli batch-done --external-id "$EXT1" --batch 1 --expected-batches 2 --dir "$WORK/r1/b1" >/dev/null \
    || fail "complete" "CLI batch-done of b1 failed"
cli complete --external-id "$EXT1" --batch 1 --expected-batches 2 --wait 120 >/dev/null \
    || fail "complete" "CLI complete failed"
[ "$(run_status "$RUN1")" = COMPLETED ] || fail "complete" "the run is not COMPLETED: $(short < "$WORK/run-$RUN1.json")"
ok "complete"

# 5. Final report of the run
begin
REPORT1="$(json_field "$WORK/run-$RUN1.json" reportUuid)"
[ -n "$REPORT1" ] || fail "final report" "the run has no reportUuid"
R1="$BASE/allure/reports/$REPORT1"
expect_code "final report" "$R1/index.html" 200
get "$R1/widgets/summary.json" "$WORK/summary-run1.json" >/dev/null
[ "$(summary_total "$WORK/summary-run1.json")" = 4 ] \
    || fail "final report" "summary total is not 4: $(short < "$WORK/summary-run1.json")"
# The generator renames an attachment to a hash name. The test case of "testOne" gives the new name.
get "$R1/data/suites.json" "$WORK/suites.json" >/dev/null
uid_one="$(sed -n 's/.*"name":"testOne","uid":"\([0-9a-f]*\)".*/\1/p' "$WORK/suites.json" | head -1)"
[ -n "$uid_one" ] || fail "final report" "no test case testOne in suites.json: $(short < "$WORK/suites.json")"
get "$R1/data/test-cases/$uid_one.json" "$WORK/case-one.json" >/dev/null
stored="$(grep -o '"source":"[^"]*\.bin"' "$WORK/case-one.json" | head -1 | sed 's/"source":"\(.*\)"/\1/')"
[ -n "$stored" ] || fail "final report" "no attachment in the test case testOne: $(short < "$WORK/case-one.json")"
RANGE_URL="$R1/data/attachments/$stored"
status="$(curl -s --max-time 60 -r 0-99 -D "$WORK/range.hdr" -o "$WORK/range.bin" -w '%{http_code}' "$RANGE_URL" || true)"
[ "$status" = 206 ] || fail "final report" "Range request answered $status, expected 206 ($RANGE_URL)"
[ "$(wc -c < "$WORK/range.bin")" = 100 ] || fail "final report" "Range answer has $(wc -c < "$WORK/range.bin") bytes, expected 100"
head -c 100 "$ATTACH_FILE" | cmp -s - "$WORK/range.bin" || fail "final report" "Range bytes differ from the fixture"
ok "final report from the run (total 4, Range 206)"

# 6. Final report from a zip: upload the zip of the report as a new report
begin
status="$(api -o "$WORK/report.zip" -w '%{http_code}' "$BASE/api/report/$REPORT1/archive")"
[ "$status" = 200 ] || fail "zip report" "GET archive answered $status"
status="$(api -o "$WORK/upload.json" -w '%{http_code}' -X POST \
    -F "allureReportArchive=@$WORK/report.zip;type=application/zip" "$BASE/api/report/smoke-upload-$$")"
[ "$status" = 201 ] || fail "zip report" "POST /api/report/... answered $status: $(short < "$WORK/upload.json")"
REPORT2="$(json_field "$WORK/upload.json" uuid)"
[ -n "$REPORT2" ] || fail "zip report" "no uuid in $(short < "$WORK/upload.json")"
R2="$BASE/allure/reports/$REPORT2"
expect_code "zip report" "$R2/index.html" 200
get "$R2/widgets/summary.json" "$WORK/summary-zip.json" >/dev/null
[ "$(summary_total "$WORK/summary-zip.json")" = 4 ] \
    || fail "zip report" "summary total is not 4: $(short < "$WORK/summary-zip.json")"
ok "final report from a zip (total 4)"

# 7. History: the second run has the first run in its history
begin
for d in b0 b1; do
    cli sync --external-id "$EXT2" --batch "${d#b}" --expected-batches 2 --dir "$WORK/r2/$d" >/dev/null \
        || fail "history" "CLI sync of $d (run 2) failed"
    cli batch-done --external-id "$EXT2" --batch "${d#b}" --expected-batches 2 --dir "$WORK/r2/$d" >/dev/null \
        || fail "history" "CLI batch-done of $d (run 2) failed"
done
cli complete --external-id "$EXT2" --batch 1 --expected-batches 2 --wait 120 >/dev/null \
    || fail "history" "CLI complete (run 2) failed"
RUN2="$(run_id_of "$EXT2")"
[ "$(run_status "$RUN2")" = COMPLETED ] || fail "history" "run 2 is not COMPLETED: $(short < "$WORK/run-$RUN2.json")"
REPORT3="$(json_field "$WORK/run-$RUN2.json" reportUuid)"
get "$BASE/allure/reports/$REPORT3/widgets/history-trend.json" "$WORK/trend.json" >/dev/null
trend_items="$(grep -o '"reportUrl"' "$WORK/trend.json" | wc -l)"
[ "$trend_items" -ge 2 ] || fail "history" "history-trend has $trend_items entries, expected 2 or more: $(short < "$WORK/trend.json")"
# The history of each test has one item for each run: 4 tests with 2 runs give 8 items.
get "$BASE/allure/reports/$REPORT3/history/history.json" "$WORK/history.json" >/dev/null
history_items="$(grep -o '"uid"' "$WORK/history.json" | wc -l)"
[ "$history_items" -ge 8 ] || fail "history" "history.json has $history_items items, expected 8 or more: $(short < "$WORK/history.json")"
ok "history ($trend_items trend entries, $history_items test history items)"

# 8. Pages and run list
begin
get "$BASE/app/runs" "$WORK/runs.html" >/dev/null
[ "$(code "$BASE/app/runs")" = 200 ] || fail "pages" "GET /app/runs did not answer 200"
grep -q "$RUN1" "$WORK/runs.html" || fail "pages" "/app/runs does not show the run $RUN1"
expect_code "pages" "$BASE/app/reports" 200
api -o "$WORK/list.json" "$BASE/api/run?path=$REPORT_PATH"
grep -q "$RUN1" "$WORK/list.json" && grep -q "$RUN2" "$WORK/list.json" \
    || fail "pages" "GET /api/run?path=$REPORT_PATH does not list both runs: $(short < "$WORK/list.json")"
ok "pages and run list"

# 9. Restart on the same store
if [ "$OWN" = 1 ] || [ -n "$RESTART_CMD" ]; then
    begin
    runs_before="$(grep -o '"runId":"[^"]*"\|"status":"[A-Z_]*"' "$WORK/list.json" | tr '\n' ' ')"
    if [ "$OWN" = 1 ]; then
        check_log_clean 1 "before the restart"
        log_lines="$(docker logs "$SERVER" 2>&1 | wc -l)"
        docker stop "$SERVER" >/dev/null
        docker start "$SERVER" >/dev/null
        mapped_url || fail "restart" "no host port after the restart"
    else
        bash -c "$RESTART_CMD" >/dev/null 2>&1 || fail "restart" "the restart command failed"
    fi
    wait_for "restart health" 90 health_up
    # The host port can change after a restart, so build the report URLs again.
    R1="$BASE/allure/reports/$REPORT1"
    R2="$BASE/allure/reports/$REPORT2"
    expect_code "restart" "$R1/index.html" 200
    expect_code "restart" "$R2/index.html" 200
    get "$R1/widgets/summary.json" "$WORK/summary-run1-after.json" >/dev/null
    get "$R2/widgets/summary.json" "$WORK/summary-zip-after.json" >/dev/null
    cmp -s "$WORK/summary-run1.json" "$WORK/summary-run1-after.json" || fail "restart" "summary of the run report changed"
    cmp -s "$WORK/summary-zip.json" "$WORK/summary-zip-after.json" || fail "restart" "summary of the zip report changed"
    [ "$(run_status "$RUN1")" = COMPLETED ] || fail "restart" "run 1 is not COMPLETED after the restart"
    [ "$(run_status "$RUN2")" = COMPLETED ] || fail "restart" "run 2 is not COMPLETED after the restart"
    api -o "$WORK/list-after.json" "$BASE/api/run?path=$REPORT_PATH"
    runs_after="$(grep -o '"runId":"[^"]*"\|"status":"[A-Z_]*"' "$WORK/list-after.json" | tr '\n' ' ')"
    [ "$runs_before" = "$runs_after" ] || fail "restart" "the run list changed: before $runs_before / after $runs_after"
    # A third run, one batch: its history has the first two runs.
    cli sync --external-id "$EXT3" --batch 0 --expected-batches 1 --dir "$WORK/r3/b0" >/dev/null \
        || fail "restart" "CLI sync (run 3) failed"
    cli batch-done --external-id "$EXT3" --batch 0 --expected-batches 1 --dir "$WORK/r3/b0" >/dev/null \
        || fail "restart" "CLI batch-done (run 3) failed"
    cli complete --external-id "$EXT3" --batch 0 --expected-batches 1 --wait 120 >/dev/null \
        || fail "restart" "CLI complete (run 3) failed"
    RUN3="$(run_id_of "$EXT3")"
    [ "$(run_status "$RUN3")" = COMPLETED ] || fail "restart" "run 3 is not COMPLETED: $(short < "$WORK/run-$RUN3.json")"
    REPORT4="$(json_field "$WORK/run-$RUN3.json" reportUuid)"
    get "$BASE/allure/reports/$REPORT4/widgets/history-trend.json" "$WORK/trend3.json" >/dev/null
    trend3="$(grep -o '"reportUrl"' "$WORK/trend3.json" | wc -l)"
    [ "$trend3" -ge 3 ] || fail "restart" "history-trend of run 3 has $trend3 entries, expected 3 or more"
    if [ "$OWN" = 1 ]; then
        check_log_clean "$((log_lines + 1))" "restart"
    fi
    ok "restart (reports, runs and history kept, trend $trend3 entries)"
else
    echo "SKIP restart (no --restart-cmd)"
fi

echo "ALL CHECKS PASSED in $((SECONDS - STARTED)) s"
