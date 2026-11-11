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

Off by default. Start the proxy with `-Dsniffa.seamless-switch=true` (or the environment variable
`SNIFFA_SEAMLESS_SWITCH=true`) to turn it on; the boot banner says whether it is on.

When a 1.20.5+ client switches to a server whose last configuration round (for any player on the
same protocol version) produced the same fingerprint the client holds - registries, tags and
feature flags, see `RegistryFingerprint` - the proxy keeps the client in its world and answers the
destination's configuration phase itself: known packs as the client answered them before, keep
alives, pings, and resource packs the client already has. Once the destination has finished, its
data is fingerprinted again. If it still matches, the client gets JoinGame and Respawn, after the
proxy has removed what the previous server left behind (scoreboard objectives, teams, locator bar
waypoints, boss bars). The switch is logged as `[switch] ... seamless, registries identical (...)`.

If anything does not match or is unexpected (changed registries, a different known packs offer, a
new resource pack, a configuration packet it does not know, a plugin message on a proxy channel, or
more than `sniffa.seamless-switch.timeout-ms`, default 5000 ms), the client is put through the
configuration state after all and everything the destination sent is replayed to it. The switch is
then logged as `seamless fallback (<reason>), ...`. The player is never kicked for it.

Only clients whose packet ids the proxy knows switch seamlessly: 1.21.11 and 26.2 (see
`ClientResidue`). Other versions switch as before.

`tools/seamless-test/run.sh` tests it end to end with a real client in Docker; see the comment at
its top.
