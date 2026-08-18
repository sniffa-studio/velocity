# sniffa-velocity

Ein Fork von [PaperMC/Velocity](https://github.com/PaperMC/Velocity) für die Sniffa-Studio-Infrastruktur.

Die Original-README von Velocity liegt als [UPSTREAM-README.md](UPSTREAM-README.md) daneben.

## Warum ein Fork

Genau ein Grund, und der ist konkret: **nahtloser Serverwechsel**.

Ab Minecraft 1.20.2 schickt Velocity den Client bei jedem Serverwechsel durch den
Configuration-State. `ClientPlaySessionHandler` sagt selbst, warum das weh tut:

```java
// Config state clears everything in the client. No need to clear later.
```

Der Client leert alles und zeigt „Loading terrain". Zwischen Lobby, Gameshow und Hide & Seek
sieht der Spieler das mehrfach pro Runde.

Der schnelle Pfad existiert in Velocity noch (`doFastClientServerSwitch` — JoinGame + Respawn,
ohne Entity-ID-Rewrites), wird für 1.20.2+ aber nicht mehr benutzt.

**Warum das kein Plugin sein kann:** Der einzige API-Haken an dieser Stelle ist
`PlayerEnterConfigurationEvent`, und der ist ein nacktes Record — nicht `Cancellable`, kein
Rückgabewert. Ein Plugin darf zuschauen, nicht eingreifen.

Alles andere, was wir am Proxy brauchen — Zugangskontrolle, Server-Registry, MOTD, Commands —
liegt in `sniffa-proxy` als normales Plugin und bleibt dort.

## Die Regel

> **Was ein Plugin sein kann, wird ein Plugin.**

Jeder Patch hier kostet bei jeder Velocity-Version Rebase-Zeit. Der Fork bleibt nur wartbar,
solange er klein bleibt. Wenn du überlegst, etwas hier reinzuschreiben: prüfe erst, ob die
Velocity-API es hergibt. Tut sie es, gehört es nach `sniffa-proxy`.

## Stand

| | |
|---|---|
| Basiert auf | `upstream/dev/4.0.0` |
| Upstream-Basis | Tag `upstream-base` |
| Eigene Patches | *noch keine* |
| Lizenz | GPL-3.0 (von Velocity geerbt, bleibt) |

Solange „eigene Patches" leer ist, ist dieser Build byte-nah an offiziellem Velocity. Das ist
Absicht: erst läuft der Fork unverändert in Produktion, dann kommt der erste Patch.

## Bauen

```bash
./gradlew build
```

Ergebnis: `proxy/build/libs/velocity-*-all.jar`

### Windows: einmalig nötig

Velocity hat Pfade, die über das Windows-Limit von 260 Zeichen gehen. Ohne das hier bricht
schon der Checkout ab, mit irreführender Meldung („Filename too long"):

```bash
git config core.longpaths true
```

Ist im geklonten Repo lokal gesetzt, aber ein frischer Clone braucht es wieder — am besten
global setzen.

## Von Upstream aktualisieren

```bash
git fetch upstream
git merge upstream/dev/4.0.0
```

Solange wir wenige, kleine Patches haben, ist das ein Merge ohne Konflikte. Wird es je ein
Kampf, ist das das Signal, dass der Fork zu groß geworden ist — dann Patches rauswerfen,
nicht durchbeißen.

Nach jedem Upstream-Update: bauen, auf `proxy-1` deployen, und **einen Serverwechsel testen**.
Der Wechsel-Pfad ist genau der Code, den wir anfassen, und genau der, den Upstream am
häufigsten umbaut.

## Lizenz

Velocity steht unter GPL-3.0, dieser Fork also auch. [LICENSE](LICENSE) bleibt unverändert.
Wenn wir den Proxy an Kunden ausliefern, gehört der Quellcode dazu.
