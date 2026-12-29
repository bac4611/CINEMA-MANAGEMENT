#!/usr/bin/env bash
# Run on the VPS. This script never creates or changes database schemas/volumes.
set -Eeuo pipefail
umask 077
cd "${CINEMA_DEPLOY_DIR:-/opt/cinema}"

tag=${1:?Usage: bash scripts/deploy.sh COMMIT_SHA [COMPOSE_FILE]}
candidate=${2:-compose.prod.yml}
monitoring_source="$(dirname -- "$candidate")/monitoring"
[[ "$tag" =~ ^[0-9a-f]{40}$ ]] || { echo 'Expected a full lowercase Git commit SHA.' >&2; exit 1; }
[[ -s .env && -f "$candidate" ]] || { echo 'Configure .env and the Compose file first.' >&2; exit 1; }

# Also serialize manual invocations against GitHub Actions deployments.
exec 9>.deploy.lock
flock -w 300 9 || { echo 'Another deployment holds the lock.' >&2; exit 1; }
docker compose version

# Snapshot the candidate: rollback may use .previous-compose.yml as its input.
work=$(mktemp -d .deploy.XXXXXXXX)
trap 'rm -f "$work/candidate.yml"; rmdir "$work"' EXIT
cp -- "$candidate" "$work/candidate.yml"
candidate="$PWD/$work/candidate.yml"
previous_tag=''
if [[ -s .deployed-tag ]]; then
  previous_tag=$(cat .deployed-tag)
  [[ "$previous_tag" =~ ^[0-9a-f]{40}$ && -s .deployed-compose.yml ]] || {
    echo 'Invalid deployment state; inspect .deployed-tag and .deployed-compose.yml.' >&2; exit 1;
  }
fi

compose() {
  local image_tag=$1 compose_file=$2
  shift 2
  CINEMA_IMAGE_TAG="$image_tag" docker compose --project-name cinema \
    --project-directory "$PWD" --env-file "$PWD/.env" -f "$compose_file" "$@"
}

# Quiet validation: the rendered configuration contains credentials.
compose "$tag" "$candidate" config --quiet
compose "$tag" "$candidate" pull cinema
echo "Starting bacdepzaiz7/cinema:$tag"
healthy() {
  local image_tag=$1 compose_file=$2

  compose "$image_tag" "$compose_file" \
    up -d cinema || return 1

  # A transient SQL connection failure can restart the JVM before it exposes readiness.
  # Compose waits for the Redis dependency; this probe is the gate for the application.
  local attempt deadline=$((SECONDS + 180))
  for ((attempt=1; attempt<=60 && SECONDS<deadline; attempt++)); do
    if compose "$image_tag" "$compose_file" exec -T cinema \
      wget -T 5 -q -O /dev/null \
      http://127.0.0.1:8081/actuator/health/readiness; then

      echo "Readiness check passed."
      return 0
    fi

    echo "Waiting for readiness: $attempt/60"
    if ((attempt < 60 && SECONDS < deadline)); then sleep 3; fi
  done

  echo "Readiness check failed after retries." >&2
  return 1
}

log_failed_startup() {
  local image_tag=$1 compose_file=$2 container_id log_file
  container_id=$(compose "$image_tag" "$compose_file" ps -a -q cinema) || return 0
  [[ -n "$container_id" ]] || return 0
  docker inspect --format 'Container status={{.State.Status}} exit={{.State.ExitCode}} restarts={{.RestartCount}} oom={{.State.OOMKilled}}' \
    "$container_id" || true
  log_file="$PWD/.startup-failure-$image_tag.log"
  if docker logs --tail 250 "$container_id" > "$log_file" 2>&1; then
    echo "Startup log saved on VPS: $log_file" >&2
    # Only exception class names go to CI. Exception messages may contain credentials.
    grep -oE '^Caused by: [A-Za-z0-9_.]+(Exception|Error)' "$log_file" | sort -u >&2 || true
    if grep -q 'Turnstile requires both the site key and the secret key' "$log_file"; then
      echo 'Startup failed: Turnstile is enabled but a key is missing.' >&2
    fi
  fi
}

if ! healthy "$tag" "$candidate"; then
  echo 'Deployment failed its health check.' >&2
  compose "$tag" "$candidate" ps || true
  log_failed_startup "$tag" "$candidate"
  if [[ -n "$previous_tag" ]]; then
    echo "Restoring previous healthy release: $previous_tag" >&2
    if ! healthy "$previous_tag" "$PWD/.deployed-compose.yml"; then
      echo 'Rollback also failed. Inspect the application and database connectivity immediately.' >&2
    fi
  else
    echo 'No previous managed release exists; inspect the failed container logs.' >&2
  fi
  exit 1
fi

# Record only healthy releases. Keep a Compose snapshot as well as the old tag.
if [[ -n "$previous_tag" && "$previous_tag" != "$tag" ]]; then
  cp .deployed-compose.yml .previous-compose.yml
  printf '%s\n' "$previous_tag" > .previous-tag
fi
cp "$candidate" .deployed-compose.yml
cp "$candidate" compose.prod.yml
printf '%s\n' "$tag" > .deployed-tag
compose "$tag" "$candidate" ps
echo "Deployment healthy: bacdepzaiz7/cinema:$tag"

# Optional and separate from the release: a monitoring problem must not fail or roll back the site.
start_monitoring() {
  if [[ -d "$monitoring_source" && ! "$monitoring_source" -ef monitoring ]]; then
    mkdir -p monitoring && cp -R -- "$monitoring_source/." monitoring/ || return 1
  fi
  [[ -f monitoring/compose.yml ]] || return 0
  # The containers run as other users and need to read these files, which hold no secrets.
  chmod -R go+rX monitoring || return 1
  docker compose --env-file "$PWD/.env" -f monitoring/compose.yml up -d || return 1
  # Prometheus reads its configuration only at startup.
  docker compose --env-file "$PWD/.env" -f monitoring/compose.yml restart prometheus
}
if grep -q '^GRAFANA_ADMIN_PASSWORD=.' .env; then
  start_monitoring || echo 'Warning: monitoring did not start; the website is unaffected.' >&2
fi
