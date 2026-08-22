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
