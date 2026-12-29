#!/usr/bin/env bash
# Isolated deployment control-flow checks: no daemon, SSH or real database used.
set -Eeuo pipefail
source_root=$(cd "$(dirname "$0")/../.." && pwd)
test_root=$(mktemp -d)
trap 'rm -rf -- "$test_root"' EXIT
mkdir -p "$test_root/bin" "$test_root/app"
export CINEMA_DEPLOY_DIR="$test_root/app"
export MOCK_LOG="$test_root/docker.log"
export PATH="$test_root/bin:$PATH"
cat > "$test_root/bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -eu
printf '%s %s\n' "${CINEMA_IMAGE_TAG:-none}" "$*" >> "$MOCK_LOG"
if [[ " $* " == *' ps -a -q cinema '* ]]; then echo mock-container; fi
if [[ "${1:-}" == logs ]]; then
  printf 'Caused by: java.lang.IllegalStateException: private-test-value\n'
fi
if [[ " $* " == *' monitoring/compose.yml '* && -n "${MOCK_MONITORING_FAIL:-}" ]]; then exit 1; fi
if [[ " $* " == *' pull '* && "${CINEMA_IMAGE_TAG:-}" == "${MOCK_PULL_FAIL_TAG:-unset}" ]]; then exit 1; fi
if [[ " $* " == *' up '* && "${CINEMA_IMAGE_TAG:-}" == "${MOCK_FAIL_TAG:-unset}" ]]; then exit 1; fi
if [[ " $* " == *' exec '* && "${CINEMA_IMAGE_TAG:-}" == "${MOCK_HTTP_FAIL_TAG:-unset}" ]]; then exit 1; fi
if [[ " $* " == *' exec '* && "${CINEMA_IMAGE_TAG:-}" == "${MOCK_HTTP_TRANSIENT_TAG:-unset}" ]] &&
   [[ $(grep -c "^$CINEMA_IMAGE_TAG .* exec " "$MOCK_LOG") == 1 ]]; then exit 1; fi
MOCK
chmod +x "$test_root/bin/docker"
cd "$CINEMA_DEPLOY_DIR"
printf 'test-only-environment\n' > .env
printf 'first-compose-snapshot\n' > compose.prod.yml
first=1111111111111111111111111111111111111111
second=2222222222222222222222222222222222222222
failed=3333333333333333333333333333333333333333
deploy() { bash "$source_root/scripts/deploy.sh" "$@"; }
expect_failure() {
  if "$@"; then echo 'Expected deployment to fail.' >&2; exit 1; fi
}

expect_failure deploy latest
[[ ! -e "$MOCK_LOG" ]]
deploy "$first"
[[ $(cat .deployed-tag) == "$first" && ! -e .previous-tag ]]
# Dependencies such as Redis must start on a fresh deployment (no --no-deps).
grep -q "^$first .* up -d cinema$" "$MOCK_LOG"
printf 'second-compose-snapshot\n' > candidate.yml
deploy "$second" candidate.yml
[[ $(cat .deployed-tag) == "$second" && $(cat .previous-tag) == "$first" ]]
[[ $(cat .previous-compose.yml) == first-compose-snapshot ]]

# An unhealthy release restores the last healthy config and still fails CI.
export MOCK_FAIL_TAG="$failed"
output=$(expect_failure deploy "$failed" candidate.yml 2>&1)
grep -q 'Caused by: java.lang.IllegalStateException$' <<< "$output"
if grep -q 'private-test-value' <<< "$output"; then
  echo 'Startup failure leaked raw application logs.' >&2
  exit 1
fi
grep -q 'private-test-value' ".startup-failure-$failed.log"
[[ $(cat .deployed-tag) == "$second" ]]
grep -q "^$second .*\.deployed-compose.yml up -d cinema$" "$MOCK_LOG"
unset MOCK_FAIL_TAG

# HTTP readiness failure must roll back even after Compose up succeeds.
: > "$MOCK_LOG"
export MOCK_HTTP_FAIL_TAG="$failed"
expect_failure deploy "$failed" candidate.yml
[[ $(cat .deployed-tag) == "$second" ]]
[[ $(cat compose.prod.yml) == second-compose-snapshot ]]
grep -q "^$second .*\.deployed-compose.yml up -d cinema$" "$MOCK_LOG"
grep -q "^$second .*\.deployed-compose.yml exec -T cinema wget .*health/readiness$" "$MOCK_LOG"
unset MOCK_HTTP_FAIL_TAG

# A starting or restarting JVM may refuse the first readiness probe.
: > "$MOCK_LOG"
export MOCK_HTTP_TRANSIENT_TAG="$second"
deploy "$second" candidate.yml
unset MOCK_HTTP_TRANSIENT_TAG
[[ $(grep -c "^$second .* exec -T cinema wget .*health/readiness$" "$MOCK_LOG") == 2 ]]
if grep -q '\.deployed-compose\.yml up -d cinema$' "$MOCK_LOG"; then
  echo 'Transient readiness failure unexpectedly triggered rollback.' >&2
  exit 1
fi

# First deployment failure has no rollback baseline and records no release.
mkdir first-failure
cp .env candidate.yml first-failure/
export MOCK_FAIL_TAG="$failed"
expect_failure env CINEMA_DEPLOY_DIR="$CINEMA_DEPLOY_DIR/first-failure" \
  bash "$source_root/scripts/deploy.sh" "$failed" candidate.yml
[[ ! -e first-failure/.deployed-tag ]]
unset MOCK_FAIL_TAG

# Rollback failure still fails CI and preserves the last healthy state files.
export MOCK_HTTP_FAIL_TAG="$failed" MOCK_FAIL_TAG="$second"
expect_failure deploy "$failed" candidate.yml
[[ $(cat .deployed-tag) == "$second" ]]
unset MOCK_HTTP_FAIL_TAG MOCK_FAIL_TAG

# Pull errors must never replace the healthy application.
export MOCK_PULL_FAIL_TAG="$failed"
expect_failure deploy "$failed" candidate.yml
[[ $(cat .deployed-tag) == "$second" ]]
unset MOCK_PULL_FAIL_TAG

# Rolling back from .previous-compose.yml must not overwrite its input too soon.
deploy "$(cat .previous-tag)" .previous-compose.yml
[[ $(cat .deployed-tag) == "$first" && $(cat .previous-tag) == "$second" ]]
[[ $(cat compose.prod.yml) == first-compose-snapshot ]]
[[ $(cat .previous-compose.yml) == second-compose-snapshot ]]
# Monitoring is opt-in, and its failure must not fail a healthy release.
mkdir -p release/monitoring
cp candidate.yml release/compose.prod.yml
echo services > release/monitoring/compose.yml
deploy "$second" release/compose.prod.yml
[[ ! -e monitoring ]]
printf 'GRAFANA_ADMIN_PASSWORD=test-only\n' >> .env
deploy "$second" release/compose.prod.yml
cmp release/monitoring/compose.yml monitoring/compose.yml
grep -q ' -f monitoring/compose.yml up -d$' "$MOCK_LOG"
export MOCK_MONITORING_FAIL=1
deploy "$first" release/compose.prod.yml 2>&1 | grep -q 'the website is unaffected'
[[ $(cat .deployed-tag) == "$first" ]]
unset MOCK_MONITORING_FAIL
if grep -Eq 'down|prune|volume rm' "$MOCK_LOG"; then
  echo 'Unexpected destructive Docker operation.' >&2; exit 1
fi
echo 'Deployment control-flow checks passed.'
