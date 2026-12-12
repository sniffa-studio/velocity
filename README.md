# Sniffa Velocity

An unofficial fork of [Velocity](https://github.com/PaperMC/Velocity), the Minecraft proxy, by
[Sniffa Studio](https://sniffa.studio). We run it on our own network and keep it in step with
upstream every week.

It adds three things to Velocity:

- **Seamless server switching.** A player moving between your servers stays in their world
  instead of sitting through "Loading terrain", as long as both servers send the same registries.
  Falls back to Velocity's normal switch whenever anything differs.
- **Server groups.** Spread logins and kick redirects over several interchangeable servers
  (fewest players, fill in order, or first up), skipping members that do not answer.
- **Waking sleeping servers.** A player heading for a stopped server waits where they are while
  your waker (any HTTP endpoint) starts it, then is moved over automatically.

Everything is off until you turn it on in `velocity.toml`. Without the `[sniffa]` sections the
proxy behaves like upstream Velocity.

## Install

1. Download `sniffa-velocity-<version>.jar` from [Releases](../../releases).
2. Replace your Velocity jar with it. Java 21 or newer, the same as Velocity.
3. Add what you want to `velocity.toml`:

```toml
[sniffa.seamless-switch]
enabled = true
signed-chat = true

[sniffa.groups.lobby]
servers = ["lobby-1", "lobby-2"]
strategy = "least-players"

[sniffa.wake]
url = "https://your-waker.example/wake"
servers = ["survival"]
hold-on = "lobby"
```

`/velocity reload` applies changes. Every option, how seamless switching decides, and the test
harness that checks it with a real Minecraft client are in [docs/README.md](docs/README.md).

## Versions

Seamless switching works for 1.21.11, 26.2, 26.3 and 26.4 clients; other versions switch as
usual. Groups and waking work for every version Velocity supports.

## Support

This is the proxy we use ourselves, shared as is. Bugs in the fork's features: open an issue with
steps to reproduce. Questions and setup help are not covered. Problems that also happen with
upstream Velocity belong to [PaperMC](https://github.com/PaperMC/Velocity/issues). Security
issues: see [SECURITY.md](SECURITY.md).

Pull requests are welcome after an issue, so we can agree on the change first.

## License

GPLv3, like Velocity. See [LICENSE](LICENSE). Velocity's own README is kept as
[UPSTREAM-README.md](UPSTREAM-README.md). "Velocity" is a project of PaperMC; this fork is not
affiliated with or endorsed by PaperMC.
