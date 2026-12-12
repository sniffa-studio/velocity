#!/bin/bash
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$(cd "$HERE/../.." && pwd)
WORK=${SEAM_WORK:-$REPO/.seamless-work}
GRADLE_HOME_DIR=${SEAM_GRADLE:-$WORK/gradle-home}
MC_VERSION=${MC_VERSION:-26.2}
if [ "${VIA:-}" = 1 ]; then PAPER_VERSION=${PAPER_VERSION:-26.2}; else PAPER_VERSION=${PAPER_VERSION:-$MC_VERSION}; fi
MODE=${1:-all}
NET=seam-net
PLAYER=seamtest
PAPER_IMAGE=itzg/minecraft-server:2026.10.0-java25
CLIENT_IMAGE=${CLIENT_IMAGE:-sniffa-mcshot:27}
DRASL_IMAGE=unmojang/drasl@sha256:f8529edf756e27bc5b8b170eb8d95e76385a74ce915e9a4997cc3b3f3639964b
CURL_IMAGE=curlimages/curl:8.11.1
PYTHON_IMAGE=python@sha256:b47659d21a60135f52f162f9a9234784dcef99bdbaf6cd57c8486bfd0eddb29d
INJECTOR_URL=https://github.com/yushijinhun/authlib-injector/releases/download/v1.2.8/authlib-injector-1.2.8.jar
INJECTOR_SHA256=9c7f4343e6c82034958ffb48c14a2cb0c85928be7283103ce17da00c6d5a7b10
DRASL=http://seam-drasl:25585
SIGNED=0
[ "$MODE" = signed ] && SIGNED=1
VIA_JARS=(
  "https://cdn.modrinth.com/data/P1OZGk5p/versions/Fkfcr89K/ViaVersion-5.12.2.jar c6af11f50e14bc1b"
  "https://cdn.modrinth.com/data/NpvuJQoq/versions/WFO37e8T/ViaBackwards-5.12.2.jar 78bc7e5fd33ecf13"
)

log() { printf '\033[36m[seam]\033[0m %s\n' "$*"; }
fail() { printf '\033[31m[seam] FAIL\033[0m %s\n' "$*"; FAILED=1; }
FAILED=0

remove_all() {
  for c in seam-client seam-proxy seam-s1 seam-s2 seam-drasl seam-waker; do
    docker ps -aq --filter "name=^${c}$" | xargs -r docker rm -f >/dev/null
  done
  docker network ls -q --filter "name=^${NET}$" | xargs -r docker network rm >/dev/null
}
cleanup() { [ "${KEEP:-}" = 1 ] || remove_all; }
trap cleanup EXIT

wait_for_log() {
  local container=$1 pattern=$2 timeout=${3:-180} since=${4:-}
  for _ in $(seq 1 "$timeout"); do
    docker logs ${since:+--since "$since"} "$container" 2>&1 | grep -aE "$pattern" >/dev/null && return 0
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
  docker image inspect "$CLIENT_IMAGE" >/dev/null 2>&1 \
    || docker build -q -t "$CLIENT_IMAGE" -f "$HERE/client.Dockerfile" "$HERE" >/dev/null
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
  if [ "$SIGNED" = 1 ]; then
    local injector=$WORK/authlib-injector.jar
    [ -s "$injector" ] || curl -sSfLo "$injector" "$INJECTOR_URL"
    [ "$(sha256sum "$injector" | cut -c1-64)" = "$INJECTOR_SHA256" ] || { fail "checksum of $injector"; exit 1; }
  fi
  if [ ! -s "$WORK/forwarding.secret" ]; then
    head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' > "$WORK/forwarding.secret"
  fi
  remove_all
  docker network create ${SEAM_SUBNET:+--subnet "$SEAM_SUBNET"} "$NET" >/dev/null
}

start_backend() {
  local name=$1 floor=$2 dir=$WORK/$1
  mkdir -p "$dir/config"
  rm -rf "$dir/world/datapacks/seamtest" "$dir/slow-configure"
  if [ "$name" = s2 ] && [ -s "$WORK/slow-configure.jar" ]; then
    mkdir -p "$dir/plugins" && cp "$WORK/slow-configure.jar" "$dir/plugins/"
  fi
  sed "s|@SECRET@|$(cat "$WORK/forwarding.secret")|" "$HERE/paper-global.yml" > "$dir/config/paper-global.yml"
  local signed=()
  if [ "$SIGNED" = 1 ]; then
    cp "$WORK/authlib-injector.jar" "$dir/authlib-injector.jar"
    sed -i 's/online-mode: false/online-mode: true/' "$dir/config/paper-global.yml"
    signed=(-e ENFORCE_SECURE_PROFILE=TRUE -e JVM_OPTS="-javaagent:/data/authlib-injector.jar=$DRASL/authlib-injector")
  fi
  docker run -d --name "seam-$name" --network "$NET" -v "$dir":/data "${signed[@]}" \
    -e EULA=TRUE -e TYPE=PAPER -e VERSION="$PAPER_VERSION" -e PAPER_CHANNEL="${PAPER_CHANNEL:-default}" -e ONLINE_MODE=false -e MEMORY=1G \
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

build_slow_plugin() {
  local src=$HERE/slow-configure
  docker run --rm --name seam-plugin-build -v "$src":/src:ro -v "$WORK/s2/libraries":/libs:ro \
    -v "$WORK":/out eclipse-temurin:25-jdk bash -c 'set -e; mkdir -p /tmp/b
      javac -d /tmp/b -cp "$(find /libs -name "*.jar" | paste -sd:)" /src/seamtest/SlowConfigure.java
      cp /src/plugin.yml /tmp/b/ && jar cf /out/slow-configure.jar -C /tmp/b .' >"$WORK/plugin-build.log" 2>&1 \
    || { cat "$WORK/plugin-build.log"; fail "slow-configure plugin did not build"; exit 1; }
}

start_backends() {
  log "starting backends"
  start_backend s1 grass_block
  start_backend s2 snow_block
  for s in s1 s2; do
    wait_for_log "seam-$s" 'Done \(' 600 || { docker logs --tail 40 "seam-$s"; fail "$s did not start"; exit 1; }
  done
  if [ ! -s "$WORK/s2/plugins/slow-configure.jar" ]; then
    log "building the plugin that can slow down s2's configuration phase"
    build_slow_plugin
    mkdir -p "$WORK/s2/plugins" && cp "$WORK/slow-configure.jar" "$WORK/s2/plugins/"
    local since
    since=$(date -u +%Y-%m-%dT%H:%M:%SZ)
    docker restart seam-s2 >/dev/null
    wait_for_log seam-s2 'Done \(' 600 "$since" || { fail "s2 did not restart"; exit 1; }
  fi
  docker logs seam-s2 2>&1 | grep -a "SeamSlowConfigure" >/dev/null || { fail "slow-configure plugin not loaded on s2"; exit 1; }
  for s in s1 s2; do
    decorate_backend "$s"
  done
}

start_proxy() {
  local seamless=$1 dir=$WORK/proxy
  rm -rf "$dir" && mkdir -p "$dir"
  cp "$HERE/velocity.toml" "$dir/velocity.toml"
  local options=()
  if [ "$SIGNED" = 1 ]; then
    sed -i -e 's/^online-mode = false/online-mode = true/' -e 's/^force-key-authentication = true/force-key-authentication = false/' "$dir/velocity.toml"
    printf '\n[sniffa.seamless-switch]\nenabled = %s\nsigned-chat = true\n' "$seamless" >> "$dir/velocity.toml"
    options=(-Dmojang.sessionserver="$DRASL/session/minecraft/hasJoined")
  else
    options=(-Dsniffa.seamless-switch="$seamless")
  fi
  if [ -n "${WAKE:-}" ]; then
    printf 'wake-token' > "$dir/wake.token"
    printf '\n[sniffa.wake]\nurl = "http://seam-waker:8080/wake"\ntoken-file = "wake.token"\nservers = ["s2"]\nhold-on = "s1"\ntimeout-seconds = 300\nstarting = "<gray><server> startet (<seconds>s)"\n' >> "$dir/velocity.toml"
  fi
  if [ -n "${GROUP:-}" ]; then
    printf '\n[sniffa.groups.lobby]\nservers = ["s1", "s2"]\nstrategy = "%s"\n' "$GROUP" >> "$dir/velocity.toml"
  fi
  cp "$WORK/forwarding.secret" "$dir/forwarding.secret"
  cp "$(ls "$REPO"/proxy/build/libs/*-all.jar | head -1)" "$dir/velocity.jar"
  if [ "${VIA:-}" = 1 ]; then
    mkdir -p "$dir/plugins" && cp "$WORK"/via/*.jar "$dir/plugins/"
  fi
  docker run -d --name seam-proxy --network "$NET" -v "$dir":/proxy -w /proxy \
    eclipse-temurin:25-jre java -Xmx512M "${options[@]}" -jar velocity.jar >/dev/null
  wait_for_log seam-proxy 'Done \(' 120 || { docker logs --tail 40 seam-proxy; fail "proxy did not start"; exit 1; }
}

start_drasl() {
  log "starting the login server"
  rm -rf "$WORK/drasl" && mkdir -p "$WORK/drasl/config" "$WORK/drasl/state"
  cp "$HERE/drasl.toml" "$WORK/drasl/config/config.toml"
  docker run -d --name seam-drasl --network "$NET" -v "$WORK/drasl/config":/etc/drasl:ro \
    -v "$WORK/drasl/state":/var/lib/drasl "$DRASL_IMAGE" >/dev/null
  wait_for_log seam-drasl 'server started' 60 || { docker logs --tail 20 seam-drasl; fail "login server did not start"; exit 1; }
  local password
  password=$(head -c 18 /dev/urandom | base64 | tr -dc 'A-Za-z0-9')
  docker run --rm --network "$NET" "$CURL_IMAGE" -s -o /dev/null \
    --data-urlencode "playerName=$PLAYER" --data-urlencode "password=$password" \
    --data-urlencode "returnUrl=$DRASL/web/registration" "$DRASL/web/register"
  local login
  login=$(docker run --rm --network "$NET" "$CURL_IMAGE" -s -H 'Content-Type: application/json' \
    -d "{\"agent\":{\"name\":\"Minecraft\",\"version\":1},\"username\":\"$PLAYER\",\"password\":\"$password\"}" \
    "$DRASL/authlib-injector/authserver/authenticate")
  ACCESS_TOKEN=$(python3 -c 'import json,sys; print(json.load(sys.stdin)["accessToken"])' <<<"$login")
  PLAYER_UUID=$(python3 -c 'import json,sys; print(json.load(sys.stdin)["selectedProfile"]["id"])' <<<"$login")
  [ -n "$ACCESS_TOKEN" ] && [ -n "$PLAYER_UUID" ] || { fail "could not log $PLAYER in"; exit 1; }
}

start_client() {
  local signed=()
  if [ "$SIGNED" = 1 ]; then
    signed=(-v "$WORK/authlib-injector.jar":/authlib-injector.jar:ro -e USER_TYPE=msa
      -e AGENT="-javaagent:/authlib-injector.jar=$DRASL/authlib-injector"
      -e ACCESS_TOKEN="$ACCESS_TOKEN" -e PLAYER_UUID="$PLAYER_UUID")
  fi
  docker run -d --name seam-client --network "$NET" "${signed[@]}" \
    -v "$WORK/client-$MC_VERSION":/client -v "$HERE/client.sh":/client.sh:ro -v "$RESULTS":/shot \
    -e NAME="$PLAYER" -e SERVER=seam-proxy:25565 --entrypoint bash "$CLIENT_IMAGE" /client.sh >/dev/null
  local first=${1:-s1}
  wait_for_log seam-proxy "\[login\] $PLAYER -> $first" 400 || { fail "client did not join $first"; return 1; }
  rcon "$first" bossbar set seam:bar players "$PLAYER"
  sleep 20
  docker exec seam-client bash -c 'W=$(xdotool search --onlyvisible --name Minecraft | head -1); [ -n "$W" ] && xdotool windowactivate "$W"' >/dev/null 2>&1 || true
  shot joined
}

shot() { docker exec -e DISPLAY=:99 seam-client import -window root "/shot/$1.png"; }

switch_lines() { docker logs seam-proxy 2>&1 | grep -c "\[switch\] $PLAYER -> " || true; }

switch_to() {
  local target=$1 label=$2 before
  before=$(switch_lines)
  mkdir -p "$RESULTS/$label"
  docker exec -d -e DISPLAY=:99 seam-client bash -c "for i in \$(seq -w 1 30); do import -window root /shot/$label/f\$i.png; done"
  sleep 0.3
  docker exec -e DISPLAY=:99 seam-client bash -c "xdotool key slash; sleep 0.6; xdotool type --delay 25 'server $target'; sleep 0.2; xdotool key Return"
  if [ -n "${3:-}" ]; then
    sleep 1
    "$3"
  fi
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

event_ns() {
  docker logs -t "seam-$1" 2>&1 | grep -a "$PLAYER $2 the game" | tail -1 | cut -d' ' -f1 \
    | xargs -r -I{} date -d {} +%s%N
}

quit_before_join() {
  local label=$1 from=$2 to=$3 quit join
  quit=$(event_ns "$from" left)
  join=$(event_ns "$to" joined)
  if [ -n "$quit" ] && [ -n "$join" ] && [ "$quit" -lt "$join" ]; then
    echo "  ok   $label: left $from $(( (join - quit) / 1000000 ))ms before joining $to" | tee -a "$RESULTS/summary.txt"
  else
    fail "$label: did not leave $from before joining $to"
    echo "  FAIL $label: quit on $from ($quit) not before join on $to ($join)" >> "$RESULTS/summary.txt"
  fi
}

kick_from_s1() { rcon s1 kick "$PLAYER" Round over; }

say() {
  docker exec -e DISPLAY=:99 seam-client bash -c "xdotool key t; sleep 0.6; xdotool type --delay 25 '$1'; sleep 0.2; xdotool key Return"
  sleep 3
}

chat_arrived() {
  local server=$1 text=$2
  if docker logs "seam-$server" 2>&1 | grep -aF "<$PLAYER> $text" >/dev/null; then
    echo "  ok   $server got the signed message \"$text\"" | tee -a "$RESULTS/summary.txt"
  else
    fail "$server did not get \"$text\""
    echo "  FAIL $server: no \"$text\" in its log" >> "$RESULTS/summary.txt"
  fi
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
  local unexpected
  unexpected=$(grep -aE "\[connected player\] $PLAYER .*has disconnected|$PLAYER .*(lost connection|kicked)" \
    "$RESULTS/proxy.log" | grep -av "kicked from server s1: Round over" || true)
  if [ -n "$unexpected" ]; then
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
  grep -aE '\[sniffa\] seamless switching off \(-Dsniffa.seamless-switch\)' "$RESULTS/proxy.log" >/dev/null || fail "boot line does not say off"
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
  quit_before_join 2-to-s1 s2 s1
  switch_to s2 3-to-s2
  quit_before_join 3-to-s2 s1 s2
  switch_to s1 4-to-s1
  quit_before_join 4-to-s1 s2 s1
  log "s1 kicks the player while s2 is still being configured"
  touch "$WORK/s2/slow-configure"
  switch_to s2 5-to-s2-kicked kick_from_s1
  rm -f "$WORK/s2/slow-configure"
  quit_before_join 5-to-s2-kicked s1 s2
  switch_to s1 6-to-s1
  quit_before_join 6-to-s1 s2 s1
  log "adding a tag on s2 behind the proxy's back"
  cp -r "$HERE/datapack" "$WORK/s2/world/datapacks/seamtest"
  rcon s2 minecraft:reload
  sleep 5
  switch_to s2 7-to-s2-changed
  switch_to s1 8-to-s1
  switch_to s2 9-to-s2
  save_logs
  local same='seamless, registries identical' changed='seamless fallback \(registries changed.*not skippable, registries differ.*tags'
  local kicked='seamless fallback \(previous server left\)'
  if [ "${VIA:-}" = 1 ]; then
    same="$same|not skippable"; changed="$changed|not skippable"; kicked="$kicked|not skippable"
  fi
  expect 1-to-s2 'SKIPPABLE|not skippable'
  expect 2-to-s1 "$same"
  expect 3-to-s2 "$same"
  expect 4-to-s1 "$same"
  expect 5-to-s2-kicked "$kicked"
  expect 6-to-s1 "$same"
  expect 7-to-s2-changed "$changed"
  expect 8-to-s1 'not skippable, registries differ'
  expect 9-to-s2 'not skippable, registries differ'
  grep -aE '\[sniffa\] seamless switching ON \(-Dsniffa.seamless-switch\)' "$RESULTS/proxy.log" >/dev/null || fail "boot line does not say ON"
  finish_mode
}

run_signed() {
  RESULTS=$WORK/results/$MC_VERSION-signed; rm -rf "$RESULTS"; mkdir -p "$RESULTS"; : > "$RESULTS/summary.txt"
  log "mode signed: online mode with chat signing against a local login server"
  start_proxy true
  start_client
  say "hello from s1"
  chat_arrived s1 "hello from s1"
  switch_to s2 1-to-s2
  say "hello from s2"
  chat_arrived s2 "hello from s2"
  switch_to s1 2-to-s1
  say "back on s1"
  chat_arrived s1 "back on s1"
  switch_to s2 3-to-s2
  say "back on s2"
  chat_arrived s2 "back on s2"
  save_logs
  expect 1-to-s2 'SKIPPABLE|not skippable'
  expect 2-to-s1 'seamless, registries identical'
  expect 3-to-s2 'seamless, registries identical'
  grep -aE '\[sniffa\] seamless switching ON \(velocity.toml\), signed chat on' "$RESULTS/proxy.log" >/dev/null \
    || fail "velocity.toml did not turn seamless switching and signed chat on"
  if grep -aiE "chat_validation|chat validation|Invalid signature|out-of-order|profile public key" \
      "$WORK"/s1/logs/latest.log "$WORK"/s2/logs/latest.log "$RESULTS/proxy.log" >/dev/null 2>&1; then
    fail "a server complained about the chat signature"
  fi
  finish_mode
}

run_groups() {
  RESULTS=$WORK/results/$MC_VERSION-groups; rm -rf "$RESULTS"; mkdir -p "$RESULTS"; : > "$RESULTS/summary.txt"
  log "mode groups: s1 and s2 form a group, s1 goes down, a new player has to land on s2"
  GROUP=first start_proxy false
  grep -aE '\[sniffa\] group lobby: s1, s2 \(first\)' <(docker logs seam-proxy 2>&1) >/dev/null || fail "group not read"
  docker stop seam-s1 >/dev/null
  wait_for_log seam-proxy '\[groups\] s1 does not answer' 40 || fail "proxy did not notice s1 is down"
  start_client s2 && echo "  ok   joined s2 while try points at s1 and s1 is down" | tee -a "$RESULTS/summary.txt"
  docker start seam-s1 >/dev/null
  wait_for_log seam-s1 'Done \(' 600 "$(date -u -d '-5 sec' +%Y-%m-%dT%H:%M:%SZ)" || fail "s1 did not come back"
  wait_for_log seam-proxy '\[groups\] s1 answers again' 40 || fail "proxy did not notice s1 is back"
  save_logs
  finish_mode
}

run_wake() {
  RESULTS=$WORK/results/$MC_VERSION-wake; rm -rf "$RESULTS"; mkdir -p "$RESULTS"; : > "$RESULTS/summary.txt"
  log "mode wake: s2 sleeps, the player asks for it, the waker is called and the player is moved over"
  rm -rf "$WORK/wake" && mkdir -p "$WORK/wake"
  docker run -d --name seam-waker --network "$NET" -v "$WORK/wake":/wake -v "$HERE/waker.py":/waker.py:ro \
    "$PYTHON_IMAGE" python /waker.py >/dev/null
  docker stop seam-s2 >/dev/null
  WAKE=1 start_proxy false
  grep -aE '\[sniffa\] wake s2 through http://seam-waker:8080/wake, waiting on s1' <(docker logs seam-proxy 2>&1) >/dev/null \
    || fail "wake settings not read"
  start_client s1
  docker exec -e DISPLAY=:99 seam-client bash -c "xdotool key slash; sleep 0.6; xdotool type --delay 25 'server s2'; sleep 0.2; xdotool key Return"
  for _ in $(seq 1 30); do [ -s "$WORK/wake/requests.jsonl" ] && break; sleep 1; done
  if grep -q '"server": "s2", "player": "seamtest"' "$WORK/wake/requests.jsonl" 2>/dev/null \
      && grep -q '"auth": "Bearer wake-token"' "$WORK/wake/requests.jsonl"; then
    echo "  ok   the waker was asked for s2 by seamtest with the token" | tee -a "$RESULTS/summary.txt"
  else
    fail "the waker was not asked as expected"
  fi
  sleep 3
  shot waiting-on-s1
  docker logs seam-proxy 2>&1 | grep -aE "\[login\] $PLAYER -> s2|\[switch\] $PLAYER -> s2" >/dev/null \
    && fail "player reached s2 before it was started"
  local since
  since=$(date -u +%Y-%m-%dT%H:%M:%SZ)
  docker start seam-s2 >/dev/null
  wait_for_log seam-s2 'Done \(' 600 "$since" || fail "s2 did not start"
  if wait_for_log seam-proxy "\[switch\] $PLAYER -> s2" 60; then
    echo "  ok   seamtest was moved to s2 once it answered" | tee -a "$RESULTS/summary.txt"
  else
    fail "seamtest was not moved to s2"
  fi
  sleep 5
  shot on-s2
  save_logs
  finish_mode
}

prepare
[ "$SIGNED" = 1 ] && start_drasl
start_backends
case "$MODE" in
  off) run_off ;;
  on) run_on ;;
  all) run_off; run_on ;;
  signed) run_signed ;;
  groups) run_groups ;;
  wake) run_wake ;;
  *) echo "usage: $0 [off|on|all|signed|groups|wake]"; exit 2 ;;
esac

log "results in $WORK/results"
cat "$WORK"/results/"$MC_VERSION"-*/summary.txt
[ "$FAILED" = 0 ] && log "PASS" || { log "FAILED"; exit 1; }
