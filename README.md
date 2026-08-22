# sniffa-velocity

A fork of PaperMC/Velocity for one thing: seamless server switching, so a player moving between
our servers does not sit through "Loading terrain" every time. Upstream's own README is kept
alongside as UPSTREAM-README.md.

## Structure

Velocity's own layout, unchanged: `api/`, `proxy/`, `native/`, `build-logic/`. Our changes sit in
`proxy/`, around the client's session handling.
