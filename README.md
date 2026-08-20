# sniffa-velocity

A fork of [PaperMC/Velocity](https://github.com/PaperMC/Velocity) for Sniffa Studio's network.

Velocity's own README is kept alongside as [UPSTREAM-README.md](UPSTREAM-README.md).

## Why this fork exists

One reason, and it is specific: **seamless server switching**.

From Minecraft 1.20.2 on, Velocity puts a switching client back through the configuration
state. `ClientPlaySessionHandler` says why that hurts, in its own words:

```java
// Config state clears everything in the client. No need to clear later.
```

The client throws everything away and shows "Loading terrain". Between lobby, gameshow and
hide & seek a player sees that several times a round.

The fast path still exists in Velocity — `doFastClientServerSwitch()`, which sends JoinGame
plus a Respawn and skips entity-ID rewriting entirely — but it is no longer used for modern
clients.

**Why this cannot be a plugin.** The only API hook at that point is
`PlayerEnterConfigurationEvent`, and it is a bare record: not `Cancellable`, no return value.
A plugin may watch the switch happen. It cannot stop it.

Everything else we want from the proxy — access control, server registry, MOTD, commands —
lives in `sniffa-proxy` as an ordinary plugin and stays there.

## The rule

> **If it can be a plugin, it is a plugin.**

Every patch here costs rebase time on every Velocity release. This fork stays maintainable
only while it stays small. Before writing anything here, check whether the Velocity API
already allows it. If it does, it belongs in `sniffa-proxy`.

## Status

| | |
|---|---|
| Based on | `upstream/dev/4.0.0` |
| Divergence point | tag `upstream-base` |
| License | GPL-3.0, inherited from Velocity, unchanged |

### Patches

**0. The boot banner — one line of upstream, no behaviour change.**

`VelocityServer.start()` calls `studio.sniffa.velocity.Banner`, which prints the wordmark, the
upstream base, and the patches below before anything else is logged. It is here mainly so that
nobody debugs this proxy as though it were stock Velocity — a log opening with "Booting up
Velocity" invites exactly that.

The patch list it prints lives in `ForkPatches`, next to the code rather than in this file: a
README nobody opens goes stale quietly, whereas that list is on the screen of everybody who starts
the proxy. Keep the two in step, and if they ever disagree, `ForkPatches` is the one that was
looked at more recently.

**1. Switch observation — measurement only, no behaviour change.**

Two questions have to be answered before the real change is worth writing, and neither can be
answered from a plugin. How long is the pause actually? And could it have been skipped?

`SwitchObservation` times a switch from the moment the client is told to reconfigure until it
is back in a world — exactly the stretch the player stares at. `RegistryFingerprint` hashes
what each server sends during configuration (SHA-256 over the `RegistrySyncPacket` payloads)
so the two can be compared: identical data means the round was a no-op and could have been
skipped, different data means it could not. One line per switch:

```
[switch] Player -> gameshow: 412ms total (380ms configuring, 32ms joining), SKIPPABLE, registries identical (a3f9c1d2e4b60781)
[switch] Player -> hideandseek: 455ms total (410ms configuring, 45ms joining), not skippable, registries differ (a3f9... -> 7b12...)
```

If the configuring phase turns out to be a rounding error, this fork is aimed at the wrong
thing and we find that out for the price of two timestamps. If it dominates, the split says
exactly how much is on the table.

At the time of writing our own servers run different Minecraft versions — lobby on 26.2, the
others on 1.21.11 — so the honest expectation for "skippable" is "rarely, for now". Aligning
the versions is probably worth more than the patch.

The fingerprint covers registry data and tags — everything the configuration phase hands a
client that it then keeps. Tags need a detour: `TagsUpdatePacket` arrives decoded into a map
with no payload left to hash, so it is encoded back out and that is hashed instead. The bytes
need not match the wire, only be the same for the same content, which they are. Two servers
sending identical tags in a different order would read as differing — the harmless direction,
since it costs a configuration round that could have been skipped rather than skipping one
that could not.

Anything a future Minecraft version adds to the configuration phase has to be folded in too,
before the verdict can be trusted to decide a real switch.

**2. Skipping the configuration state — not written yet.**

Keep the client in PLAY, let the proxy answer the backend's configuration handshake itself,
and fall back to a full reconfigure when the fingerprints disagree.

Flashbyte, a Velocity fork that built this feature, needed five follow-up commits for client
desyncs while getting it right: entity-ID rewriting, registry fingerprint mode, transition
overlay, spectator abilities. Expect the same problems and budget for them.

## Building

```bash
./gradlew build
```

Output: `proxy/build/libs/velocity-proxy-*-all.jar`

Spotless enforces formatting and rewrites file headers to Velocity's own, including on files
we add. That is left alone on purpose: changing `HEADER.txt` would conflict on every rebase.

### Windows: needed once

Velocity has paths beyond the Windows 260-character limit. Without this the checkout itself
fails, with a misleading "Filename too long":

```bash
git config core.longpaths true
```

## Deploying

The jar goes to `/srv/velocity/sniffa-velocity.jar` on the server
(`root@your-server`, key `~/.ssh/your_key`), and the container is recreated:

```bash
# Stop first. Replacing the jar under a running JVM leaves its shutdown hook unable to load
# classes it still needs, and the restart ends with a NoClassDefFoundError stack trace that looks
# like a real fault and is not one - measured on 2026-08-20, twelve ERROR lines for nothing.
ssh -i ~/.ssh/your_key root@your-server 'docker stop proxy-1'
scp -i ~/.ssh/your_key proxy/build/libs/velocity-proxy-*-all.jar \
  root@your-server:/srv/velocity/sniffa-velocity.jar
ssh -i ~/.ssh/your_key root@your-server 'docker start proxy-1'
```

**The container must name the jar explicitly, and for a while it did not.** It ran
`itzg/mc-proxy` with `TYPE=VELOCITY VERSION=LATEST`, which downloads upstream Velocity on
every start. This fork ran anyway — but only because somebody had copied it over the exact
filename the image expected. The next upstream build would have replaced it silently, and the
only symptom would have been `/perf` doing nothing.

The container is created like this. Note it is **not** compose-managed, so this block is the
only place the configuration is written down:

```bash
docker run -d --name proxy-1 \
  --network backend --restart unless-stopped --memory 2147483648 \
  -p 25565:25577 \
  -v /srv/velocity:/server \
  -e TYPE=CUSTOM \
  -e CUSTOM_FAMILY=velocity \
  -e BUNGEE_JAR_FILE=/server/sniffa-velocity.jar \
  -e RCON_PORT=25575 -e MEMORY=512m \
  itzg/mc-proxy
```

Three things about that image cost an hour between them:

- **The data directory is `/server`, not `/data`.** That is the proxy image; the server image
  uses `/data`, and every example you find online is for the server image.
- **`CUSTOM_SERVER` is the wrong variable.** It belongs to the server image too. This one wants
  `BUNGEE_JAR_FILE`, and `CUSTOM_FAMILY=velocity` so it fetches Velocity's config defaults
  rather than BungeeCord's — the whole proxy image runs off `run-bungeecord.sh` whatever the
  type is.
- **`.results.env` in the data directory is sticky.** The start script *sources* it, so a
  `TYPE` left over from a previous run silently overrides the environment variable you just
  set. Delete it when changing type, or the container will keep resolving the old one and the
  log will cheerfully report a type nobody asked for.

### The server list, and one way to break the proxy

`velocity.toml` shipped with Velocity's example servers — `lobby`, `factions` and `minigames`
on 127.0.0.1:30066-8, none of which exist. On every boot Velocity registered those three and
`sniffa-proxy` unregistered them a second later. It now carries one entry, `lobby`, pointing at
the real address: a static fallback that works if the backend call fails, rather than a
placeholder that never did.

**Do not delete a server from `[servers]` without checking `[forced-hosts]`.** Velocity
validates forced hosts against the server list at startup and *refuses to boot* if one names a
server that is gone — and because the container restarts on failure, the result is a crash loop
with the reason buried in the third line of each attempt. That is one boot's worth of downtime
for a config tidy-up, and it is how the example `factions.example.com` entry earns its keep as
a trap.

## Updating from upstream

```bash
git fetch upstream
git merge upstream/dev/4.0.0
```

Our changes are deliberately split so this stays cheap: new code lives under
`studio.sniffa.velocity`, where nothing upstream can conflict with it, and the edits inside
Velocity's own files are kept to a handful of lines.

If a merge ever turns into a fight, that is the signal the fork has grown too large — drop
patches rather than pushing through.

After every upstream update: build, deploy to `proxy-1`, and **test a server switch**. The
switch path is exactly the code we touch and exactly the code upstream rewrites most often.

## License

Velocity is GPL-3.0, so this fork is too. [LICENSE](LICENSE) is unchanged. If we ship the
proxy to a client, the source goes with it.
