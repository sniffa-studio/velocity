# sniffa-velocity

A fork of PaperMC/Velocity for one thing: seamless server switching, so a player moving between
our servers does not sit through "Loading terrain" every time. Upstream's own README is kept
alongside as UPSTREAM-README.md.

## How it works

From Minecraft 1.20.2 on, Velocity puts a switching client back through the configuration state,
which clears everything and shows "Loading terrain". Between lobby, gameshow and hide & seek a
player sees that several times a round.

The fast path still exists in Velocity's code, it is just no longer used for modern clients. This
fork puts it back. It cannot be a plugin - the decision happens below anything the API can reach.

## Seamless switching

Off by default. Turn it on in `velocity.toml`:

```toml
[sniffa.seamless-switch]
enabled = true
signed-chat = true   # also switch online-mode players with signed chat
timeout-ms = 5000    # how long to wait for the destination before falling back
quit-gap-ms = 150    # time the previous server gets to handle the quit before the join
```

`/velocity reload` applies changes. `-Dsniffa.seamless-switch=true|false` or the environment
variable `SNIFFA_SEAMLESS_SWITCH` win over the file (likewise `.signed-chat`, `.timeout-ms`,
`.quit-gap-ms` and `SNIFFA_SEAMLESS_SWITCH_SIGNED_CHAT`). After the config is read the log says
`[sniffa] seamless switching ON (velocity.toml), signed chat on` or where an override came from.

Online-mode players (signed chat) are left out until `signed-chat = true` is set as well. A 26.x client drops its chat session
on JoinGame and sends a new one. The harness mode `signed` checks this against backends enforcing
secure profiles, with keys signed by a local login server instead of Mojang's.

When a 1.20.5+ client switches to a server whose last configuration round (for any player on the
same protocol version) produced the same fingerprint the client holds - registries, tags and
feature flags, see `RegistryFingerprint` - the proxy keeps the client in its world and answers the
destination's configuration phase itself: known packs as the client answered them before, keep
alives, pings, and resource packs the client already has. Once the destination has finished, its
data is fingerprinted again. If it still matches, the proxy disconnects the previous server and waits
`sniffa.seamless-switch.quit-gap-ms` (default 150 ms, three ticks) before letting the destination
finish, so the previous server handles the quit before the destination handles the join, as on the
regular path. Then the client gets JoinGame
and Respawn after the proxy has removed what the previous server left behind (scoreboard
objectives, teams, locator bar waypoints, boss bars). The switch is logged as `[switch] ... seamless, registries identical (...)`.

If anything does not match or is unexpected (changed registries, a different known packs offer, a
new resource pack, a resource pack or cookie while proxy plugins listen for
`ServerResourcePackSendEvent` or `CookieStoreEvent`, a configuration packet it does not know, a
plugin message on a proxy channel, the previous server dropping the player, or more than
`sniffa.seamless-switch.timeout-ms`, default 5000 ms), the client is put through the
configuration state after all and everything the destination sent is replayed to it. The switch is
then logged as `seamless fallback (<reason>), ...`. The player is never kicked for it.

Only clients whose packet ids the proxy knows switch seamlessly: 1.21.11, 26.2, 26.3 and 26.4
(see `ClientResidue`; the ids come from the vanilla server's `--reports` packet list). Other
versions switch as before. The harness below runs 1.21.11, 26.2 and 26.3 clients; a 26.4 client
does not start in it (its renderer finds neither a Vulkan GPU nor a GLX visual under Xvfb), so
26.4 is covered by the unit tests and the packet report only until it is tried with a real client.

A seamless switch keeps the client out of the configuration state, so the configuration events
(`PlayerEnterConfigurationEvent`, `PlayerEnteredConfigurationEvent`, `PlayerConfigurationEvent`,
`PlayerFinishConfigurationEvent`, `PlayerFinishedConfigurationEvent`) would not fire for it. While
any plugin listens to one of them, every switch goes through the configuration state instead, and
the proxy logs once which event it was.

## Server groups

Servers that can stand in for each other form a group:

```toml
[sniffa.groups.lobby]
servers = ["lobby-1", "lobby-2", "lobby-3"]
strategy = "least-players"   # or "fill" (with max-players) or "first"
max-players = 80              # only for "fill": fill each server up to this, in order
```

A player headed for any member - the first server after login (`try`, forced hosts) or the
server a kick redirects to - is sent to the member the strategy picks instead:

- `least-players`: the member with the fewest players.
- `fill`: the first member, in the listed order, below `max-players`; when all are full, the
  emptiest.
- `first`: the first member that is up.

Members are pinged every 10 seconds; one that does not answer within 3 seconds is left out until
it answers again (`[groups] lobby-2 does not answer` / `answers again` in the log). A kick never
sends a player back to the member that kicked them. The routing runs before plugin event
handlers, so a plugin listening to `PlayerChooseInitialServerEvent` or `KickedFromServerEvent`
can still choose differently. `/server <name>` still goes to exactly that server.

## Waking sleeping servers

Servers that are stopped while nobody plays can be woken when a player heads there:

```toml
[sniffa.wake]
url = "https://waker.example/wake"   # POST {"server": "...", "player": "...", "uuid": "..."}
token-file = "wake.token"            # optional, sent as "Authorization: Bearer <content>"
servers = ["survival", "creative"]   # the servers that may be asleep
hold-on = "lobby"                    # server or group a player waits on after login
timeout-seconds = 180
starting = "<gray><server> is starting, you will be moved over (<seconds>s)"
refused = "<red><server> could not be started."
gave-up = "<red><server> did not start in time."
```

When a player heads for a listed server that does not answer a ping within 1.5 seconds, the proxy
keeps them where they are (or, right after login, sends them to `hold-on`) and calls the waker.
Any 2xx answer means the server is starting: the player sees `starting` in the action bar and is
moved over as soon as the server answers, checked every 2 seconds. Any other answer shows
`refused`, so the waker decides who may start a server. After `timeout-seconds` the player gets
`gave-up` and stays where they are. Starting the server is the waker's job: a script that runs
`docker start`, a panel's API or a backend.

### Testing it with a real client

`tools/seamless-test/run.sh [off|on|all|signed|groups|wake]` starts the proxy from the checkout with two Paper 26.2
backends (`seam-s1`, `seam-s2`) and a vanilla client (image `sniffa-mcshot:27`, built from `client.Dockerfile` when missing), all in Docker on
the private network `seam-net`. The client switches servers by typing `/server`; the script records
30 frames per switch and checks the `[switch]` lines in the proxy log. `off` runs with the feature
off. `on` runs it on: seamless switches (checking from the backend logs that the player left the
previous server before joining the next), then s1 kicks the player while a small test plugin holds
s2's configuration phase for 3 s, then a datapack tag is added on s2 behind the proxy's back to
force the fallback. `all` runs both. `signed` tests chat signing without real accounts: a local login server
([Drasl](https://github.com/unmojang/drasl), signing player keys) issues the login, the client and
both backends run [authlib-injector](https://github.com/yushijinhun/authlib-injector) against it,
the backends enforce secure profiles and the proxy runs in online mode with
`sniffa.seamless-switch.signed-chat=true`. The client chats before and after seamless switches and
every message has to reach the backend signed (Paper marks unsigned chat as `[Not Secure]`). `groups` puts s1 and s2 in a group, stops s1 and checks that a new player lands on s2 although
`try` points at s1, and that the proxy notices when s1 is back. `wake` stops s2, lists it under `[sniffa.wake]` with a small test waker, lets the
player type `/server s2`, checks the waker got the request with its token and that the player
stays on s1 until s2 is started and is then moved over. Everything is named `seam-*` and removed at the end (`KEEP=1` keeps it).

Results land in `$SEAM_WORK/results/<client version>-<mode>/`: `summary.txt`, `proxy.log`,
`client.log` and one directory of frames per switch.

| Variable | Meaning |
|---|---|
| `SEAM_WORK` | work directory, default `.seamless-work` in the repo |
| `SEAM_GRADLE` | Gradle home for the build, default `$SEAM_WORK/gradle-home` |
| `SEED_ASSETS` | an existing Minecraft `assets` directory to copy from instead of downloading |
| `SKIP_BUILD=1` | use the jar already in `proxy/build/libs` |
| `MC_VERSION` | client version, default `26.2` |
| `VIA=1` | put ViaVersion and ViaBackwards 5.12.2 on the proxy, for `MC_VERSION=1.21.11` |
| `PAPER_VERSION` | Paper version of the backends, default the client version (26.2 with `VIA=1`) |
| `PAPER_CHANNEL` | Paper build channel, e.g. `experimental` for a version without a stable build |
| `SEAM_SUBNET` | subnet for `seam-net`, for hosts where Docker has no free address pool left |

With `VIA=1` the switches are usually "not skippable": ViaBackwards 5.12.2 rewrites the 26.2
`timeline` registry differently for each backend, so 1.21.11 clients keep switching through the
configuration state. The run then only checks that every switch completes and the client stays
connected.
