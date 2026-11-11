#!/bin/bash
# Seamless switching test with a real client.
#
#   tools/seamless-test/run.sh [off|on|all]
#
# Starts the proxy from this checkout with two Paper backends and a vanilla client, all in Docker
# on a private network, makes the client switch servers by typing /server, and checks the proxy
# log. "off" runs with the feature switched off, "on" with it on, followed by a forced mismatch
# (a datapack adds a tag on s2 after the proxy has remembered s2). "all" runs both.
#
# Everything created is named seam-* and removed at the end (KEEP=1 keeps it running).
# Results: $SEAM_WORK/results/<mode>/ (proxy.log, client.log, frames per switch, summary.txt).
#
# Environment:
#   SEAM_WORK      work directory (default: <repo>/.seamless-work)
#   SEAM_GRADLE    Gradle home used for the build (default: $SEAM_WORK/gradle-home)
#   SEED_ASSETS    an existing Minecraft assets directory to copy assets from instead of downloading
#   SKIP_BUILD=1   use the jar already in proxy/build/libs
#   MC_VERSION     client version (default 26.2)
#   VIA=1          put ViaVersion and ViaBackwards on the proxy, e.g. with MC_VERSION=1.21.11.
#                  ViaBackwards 5.12.2 rewrites the timeline registry differently for each backend,
#                  so with it the switches are usually "not skippable"; the run then only checks
#                  that every switch completes and the client stays connected.
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$(cd "$HERE/../.." && pwd)
WORK=${SEAM_WORK:-$REPO/.seamless-work}
GRADLE_HOME_DIR=${SEAM_GRADLE:-$WORK/gradle-home}
MC_VERSION=${MC_VERSION:-26.2}
MODE=${1:-all}
NET=seam-net
PLAYER=seamtest
PAPER_IMAGE=itzg/minecraft-server:2026.10.0-java25
CLIENT_IMAGE=sniffa-mcshot:26
VIA_JARS=(
  "https://cdn.modrinth.com/data/P1OZGk5p/versions/Fkfcr89K/ViaVersion-5.12.2.jar c6af11f50e14bc1b"
  "https://cdn.modrinth.com/data/NpvuJQoq/versions/WFO37e8T/ViaBackwards-5.12.2.jar 78bc7e5fd33ecf13"
)

log() { printf '\033[36m[seam]\033[0m %s\n' "$*"; }
fail() { printf '\033[31m[seam] FAIL\033[0m %s\n' "$*"; FAILED=1; }
FAILED=0

remove_all() {
  for c in seam-client seam-proxy seam-s1 seam-s2; do
    docker ps -aq --filter "name=^${c}$" | xargs -r docker rm -f >/dev/null
  done
  docker network ls -q --filter "name=^${NET}$" | xargs -r docker network rm >/dev/null
}
cleanup() { [ "${KEEP:-}" = 1 ] || remove_all; }
trap cleanup EXIT

wait_for_log() {
  local container=$1 pattern=$2 timeout=${3:-180}
  for _ in $(seq 1 "$timeout"); do
    docker logs "$container" 2>&1 | grep -aE "$pattern" >/dev/null && return 0
    sleep 1
  done
  return 1
}

build_jar() {
  if [ "${SKIP_BUILD:-}" = 1 ] && ls "$REPO"/proxy/build/libs/*-all.jar >/dev/null 2>&1; then
    return
  fi
  log "building the proxy jar"
  mkdir -p "$GRADLE_HOME_DIR"
  docker run --rm --name seam-build -v "$REPO":/src -v "$GRADLE_HOME_DIR":/root/.gradle -w /src \
    eclipse-temurin:21-jdk bash -c 'apt-get update -qq >/dev/null && apt-get install -y -qq git >/dev/null 2>&1
      git config --global --add safe.directory /src
      ./gradlew --no-daemon -q :velocity-proxy:shadowJar' >"$WORK/build.log" 2>&1 \
    || { tail -30 "$WORK/build.log"; exit 1; }
}

prepare() {
  mkdir -p "$WORK"
  build_jar
  log "preparing the $MC_VERSION client"
  python3 -I "$HERE/prepare-client.py" "$MC_VERSION" "$WORK/client-$MC_VERSION" ${SEED_ASSETS:+"$SEED_ASSETS"}
  if [ "${VIA:-}" = 1 ]; then
    mkdir -p "$WORK/via"
    for entry in "${VIA_JARS[@]}"; do
      set -- $entry
      local jar=$WORK/via/$(basename "$1")
      [ -s "$jar" ] || curl -sSfLo "$jar" "$1"
      [ "$(sha512sum "$jar" | cut -c1-16)" = "$2" ] || { fail "checksum of $jar"; exit 1; }
    done
  fi
  if [ ! -s "$WORK/forwarding.secret" ]; then
    head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' > "$WORK/forwarding.secret"
  fi
  remove_all
  docker network create "$NET" >/dev/null
}

start_backend() {
  local name=$1 floor=$2 dir=$WORK/$1
  mkdir -p "$dir/config"
  rm -rf "$dir/world/datapacks/seamtest"
  sed "s|@SECRET@|$(cat "$WORK/forwarding.secret")|" "$HERE/paper-global.yml" > "$dir/config/paper-global.yml"
  docker run -d --name "seam-$name" --network "$NET" -v "$dir":/data \
    -e EULA=TRUE -e TYPE=PAPER -e VERSION=26.2 -e ONLINE_MODE=false -e MEMORY=1G \
    -e LEVEL_TYPE=FLAT -e MODE=creative -e DIFFICULTY=peaceful -e VIEW_DISTANCE=4 \
    -e SPAWN_PROTECTION=0 -e MOTD="$name" -e SPAWN_MONSTERS=false -e SPAWN_ANIMALS=false \
    -e GENERATOR_SETTINGS="{\"layers\":[{\"block\":\"minecraft:bedrock\",\"height\":1},{\"block\":\"minecraft:stone\",\"height\":2},{\"block\":\"minecraft:$floor\",\"height\":1}],\"biome\":\"minecraft:plains\"}" \
    "$PAPER_IMAGE" >/dev/null
}

rcon() { docker exec "seam-$1" rcon-cli "${@:2}" >/dev/null 2>&1 || true; }

decorate_backend() {
  local name=$1
  rcon "$name" gamerule advance_time false
  rcon "$name" gamerule doDaylightCycle false
  rcon "$name" time set noon
  rcon "$name" scoreboard objectives add seam dummy "\"Server $name\""
  rcon "$name" scoreboard objectives setdisplay sidebar seam
  rcon "$name" scoreboard players set "$name" seam 1
  rcon "$name" team add seamteam
  rcon "$name" bossbar add seam:bar "\"Boss bar of $name\""
}

start_backends() {
  log "starting backends"
  start_backend s1 grass_block
  start_backend s2 snow_block
  for s in s1 s2; do
    wait_for_log "seam-$s" 'Done \(' 600 || { docker logs --tail 40 "seam-$s"; fail "$s did not start"; exit 1; }
    decorate_backend "$s"
  done
}

start_proxy() {
  local seamless=$1 dir=$WORK/proxy
  rm -rf "$dir" && mkdir -p "$dir"
  cp "$HERE/velocity.toml" "$dir/velocity.toml"
  cp "$WORK/forwarding.secret" "$dir/forwarding.secret"
  cp "$(ls "$REPO"/proxy/build/libs/*-all.jar | head -1)" "$dir/velocity.jar"
  if [ "${VIA:-}" = 1 ]; then
    mkdir -p "$dir/plugins" && cp "$WORK"/via/*.jar "$dir/plugins/"
  fi
  docker run -d --name seam-proxy --network "$NET" -v "$dir":/proxy -w /proxy \
    eclipse-temurin:25-jre java -Xmx512M -Dsniffa.seamless-switch="$seamless" -jar velocity.jar >/dev/null
  wait_for_log seam-proxy 'Done \(' 120 || { docker logs --tail 40 seam-proxy; fail "proxy did not start"; exit 1; }
}

start_client() {
  docker run -d --name seam-client --network "$NET" \
    -v "$WORK/client-$MC_VERSION":/client -v "$HERE/client.sh":/client.sh:ro -v "$RESULTS":/shot \
    -e NAME="$PLAYER" -e SERVER=seam-proxy:25565 --entrypoint bash "$CLIENT_IMAGE" /client.sh >/dev/null
  wait_for_log seam-proxy "\[login\] $PLAYER -> s1" 400 || { fail "client did not join"; return 1; }
  rcon s1 bossbar set seam:bar players "$PLAYER"
  sleep 20
  docker exec seam-client bash -c 'W=$(xdotool search --onlyvisible --name Minecraft | head -1); [ -n "$W" ] && xdotool windowactivate "$W"' >/dev/null 2>&1 || true
  shot joined
}

shot() { docker exec -e DISPLAY=:99 seam-client import -window root "/shot/$1.png"; }

switch_lines() { docker logs seam-proxy 2>&1 | grep -c "\[switch\] $PLAYER -> " || true; }

# Types /server <target> and records frames until the proxy logs the finished switch.
switch_to() {
  local target=$1 label=$2 before
  before=$(switch_lines)
  mkdir -p "$RESULTS/$label"
  docker exec -d -e DISPLAY=:99 seam-client bash -c "for i in \$(seq -w 1 30); do import -window root /shot/$label/f\$i.png; done"
  sleep 0.3
  docker exec -e DISPLAY=:99 seam-client bash -c "xdotool key slash; sleep 0.6; xdotool type --delay 25 'server $target'; sleep 0.2; xdotool key Return"
  for _ in $(seq 1 60); do
    [ "$(switch_lines)" -gt "$before" ] && break
    sleep 0.5
  done
  sleep 6
  shot "$label/after"
  local line
  line=$(docker logs seam-proxy 2>&1 | grep "\[switch\] $PLAYER -> " | sed -n "$((before + 1))p")
  [ -n "$line" ] || line="(no switch line)"
  echo "$label: $line" >> "$RESULTS/summary.txt"
  log "$label: ${line#*INFO]: }"
  echo "$line"
}

loading_frames() {
  docker exec seam-client bash -c "cd /shot/$1 && for f in f*.png; do convert \$f -crop 300x60+20+20 -resize 1x1 -depth 8 txt:- | sed -n 2p | grep -oE '\(([0-9]+,){2}[0-9]+\)' | head -1; done" 2>/dev/null \
    | awk -F'[(,)]' '{ if (!($4 > $2 + 40 && $4 > 150)) n++ } END { print n + 0 }'
}

expect() {
  local label=$1 pattern=$2 line
  line=$(grep "^$label: " "$RESULTS/summary.txt" | tail -1)
  if grep -E "$pattern" <<<"$line" >/dev/null; then
    echo "  ok   $label matches /$pattern/ ($(loading_frames "$label")/30 frames without sky)" | tee -a "$RESULTS/summary.txt"
  else
    fail "$label does not match /$pattern/"
    echo "  FAIL $label: expected /$pattern/" >> "$RESULTS/summary.txt"
  fi
}

still_connected() {
  if grep -aE "\[connected player\] $PLAYER .*has disconnected|$PLAYER .*(lost connection|kicked)" "$RESULTS/proxy.log" >/dev/null; then
    fail "$PLAYER was disconnected"; grep -a "$PLAYER" "$RESULTS/proxy.log" | tail -5
  else
    echo "  ok   $PLAYER stayed connected" | tee -a "$RESULTS/summary.txt"
  fi
  if grep -aiE "Network Protocol Error|Disconnected|Lost connection|Exception in thread" "$RESULTS/client.log" >/dev/null 2>&1; then
    fail "client log reports a problem"; grep -iE "Network Protocol Error|Disconnected|Lost connection|Exception" "$RESULTS/client.log" | head -5
  fi
}

save_logs() {
  docker logs seam-proxy > "$RESULTS/proxy.log" 2>&1 || true
  docker logs seam-client > "$RESULTS/client.log" 2>&1 || true
}

finish_mode() {
  still_connected
  docker rm -f seam-client seam-proxy >/dev/null 2>&1 || true
}

run_off() {
  RESULTS=$WORK/results/$MC_VERSION-off; rm -rf "$RESULTS"; mkdir -p "$RESULTS"; : > "$RESULTS/summary.txt"
  log "mode off: the feature is switched off"
  start_proxy false
  start_client
  switch_to s2 1-to-s2
  rcon s2 bossbar set seam:bar players "$PLAYER"
  switch_to s1 2-to-s1
  switch_to s2 3-to-s2
  save_logs
  expect 1-to-s2 'first visit|SKIPPABLE|no earlier'
  expect 2-to-s1 'SKIPPABLE'
  expect 3-to-s2 'SKIPPABLE'
  grep -aE 'seamless switching.*off, -D' "$RESULTS/proxy.log" >/dev/null || fail "boot line does not say off"
  ! grep -a '\[seamless\]' "$RESULTS/proxy.log" >/dev/null || fail "seamless code ran while off"
  finish_mode
}

run_on() {
  RESULTS=$WORK/results/$MC_VERSION-on; rm -rf "$RESULTS"; mkdir -p "$RESULTS"; : > "$RESULTS/summary.txt"
  log "mode on: the feature is switched on"
  start_proxy true
  start_client
  switch_to s2 1-to-s2
  rcon s2 bossbar set seam:bar players "$PLAYER"
  switch_to s1 2-to-s1
  switch_to s2 3-to-s2
  switch_to s1 4-to-s1
  log "adding a tag on s2 behind the proxy's back"
  cp -r "$HERE/datapack" "$WORK/s2/world/datapacks/seamtest"
  rcon s2 minecraft:reload
  sleep 5
  switch_to s2 5-to-s2-changed
  switch_to s1 6-to-s1
  switch_to s2 7-to-s2
  save_logs
  local same='seamless, registries identical' changed='seamless fallback \(registries changed.*not skippable, registries differ.*tags'
  if [ "${VIA:-}" = 1 ]; then
    same="$same|not skippable"; changed="$changed|not skippable"
  fi
  expect 1-to-s2 'SKIPPABLE|not skippable'
  expect 2-to-s1 "$same"
  expect 3-to-s2 "$same"
  expect 4-to-s1 "$same"
  expect 5-to-s2-changed "$changed"
  expect 6-to-s1 'not skippable, registries differ'
  expect 7-to-s2 'not skippable, registries differ'
  grep -aE 'seamless switching.*ON - ' "$RESULTS/proxy.log" >/dev/null || fail "boot line does not say ON"
  finish_mode
}

prepare
start_backends
case "$MODE" in
  off) run_off ;;
  on) run_on ;;
  all) run_off; run_on ;;
  *) echo "usage: $0 [off|on|all]"; exit 2 ;;
esac

log "results in $WORK/results"
cat "$WORK"/results/"$MC_VERSION"-*/summary.txt
[ "$FAILED" = 0 ] && log "PASS" || { log "FAILED"; exit 1; }
