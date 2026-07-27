# SentinelCore

SentinelCore is a Paper anti-cheat foundation maintained by Skripted. It applies adaptive evidence accumulation to movement, click timing, and reach observations, prioritizing reliable detection and low false-positive risk over high flag volume.

> **Status:** SentinelCore is an event-driven detection foundation. It currently produces staff alerts after evidence thresholds are reached; it does not automatically kick or ban players.

## Features

- Adaptive movement-envelope validation using a state-aware movement model.
- Click-pattern analysis using CPS and rolling timing deviation.
- Reach validation against entity bounding boxes with latency compensation and obstruction awareness.
- Per-check buffer, violation, confidence, decay, reward, and alert-cooldown state.
- Player profile windows for movement, click, and reach history.
- Automatic safety exemptions for low TPS, teleports, respawns, vehicles, bypasses, and desynchronization-prone movement gaps.
- Staff alerts, compact alert history, live profile GUI, and administrative commands.
- Paper API implementation without NMS; raw packet-level movement analysis via PacketEvents.

## Architecture

```text
Paper events
  └─ DetectionListener
      ├─ MovementSample → MovementEnvelopeCheck
      ├─ ClickSample    → ClickPatternCheck
      └─ ReachSample    → ReachValidationCheck
           └─ CheckRegistry
               └─ AbstractEvidenceCheck
                   └─ EvidenceState (buffer, violations, confidence, decay, rewards)
                       └─ PunishmentService → AlertService
```

The profile subsystem maintains fixed-size numerical windows used for player-specific baselines and staff inspection. The check pipeline evaluates every applicable enabled check and combines cancellation decisions without short-circuiting evidence collection.

## Requirements

| Component | Requirement |
| --- | --- |
| Server | Paper, Purpur, Spigot, or Bukkit, Minecraft 1.17.x-1.21.x |
| Java | Java 17+ (Java 21 recommended on 1.20.5+) |
| Build tool | Maven 3.9+ |
| External plugins | None |

## Installation

1. Download the SentinelCore JAR from the repository release.
2. Place it in the server `plugins/` directory.
3. Start the Paper server once to create the configuration.
4. Review `plugins/SentinelCore/config.yml`.
5. Grant staff `sentinelcore.admin` and `sentinelcore.alerts` as appropriate.
6. Restart or run `/ac reload` after configuration changes.

## Building with Maven

```bash
git clone https://github.com/Skripted/sentinel-core.git
cd sentinel-core
mvn verify
```

The packaged plugin JAR is written to `target/sentinel-core-<version>.jar`.

## Configuration

Configuration resides in `src/main/resources/config.yml` in the distribution source and is copied to the plugin data folder on first startup.

### General

| Key | Default | Description |
| --- | ---: | --- |
| `general.minimum-tps` | `18.5` | Exempts detection while the primary server TPS is lower than this value. |
| `general.exemption-duration-ms` | `3000` | Safety-exemption duration after state transitions and desynchronization guards. |
| `general.maximum-movement-sample-ms` | `150` | Exempts a movement observation when the preceding sample gap exceeds this duration. |
| `general.maximum-movement-tick-multiplier` | `3.0` | Caps elapsed-time scaling of movement prediction. |
| `general.action-confidence` | `0.86` | Minimum accumulated confidence required before an action is emitted. |
| `general.action-violations` | `8.0` | Minimum accumulated violations required before an action is emitted. |
| `general.maximum-violations` | `20.0` | Upper bound for stored violations per player and check. |
| `general.maximum-buffer` | `12.0` | Upper bound for stored buffer per player and check. |
| `general.confidence-gain-scale` | `18.0` | Divisor that converts evidence into confidence gain. |
| `general.violation-decay-per-second` | `0.22` | Violation amount removed per second. |
| `general.buffer-decay-per-second` | `0.16` | Buffer amount removed per second. |
| `general.confidence-decay-per-second` | `0.012` | Confidence removed per second. |
| `general.reward-buffer` | `0.35` | Buffer removed after a clean sample. |
| `general.reward-violations` | `0.12` | Violations removed after a clean sample. |
| `general.reward-confidence` | `0.006` | Confidence removed after a clean sample. |
| `general.alert-cooldown-ms` | `10000` | Minimum time between staff alerts for one player and check. |
| `general.alert-permission` | `sentinelcore.alerts` | Permission required to receive staff alerts. |
| `general.bypass-permission` | `sentinelcore.bypass` | Permission that automatically exempts a player. |

### Movement check

| Key | Default | Description |
| --- | ---: | --- |
| `checks.movement.enabled` | `true` | Enables movement-envelope evaluation. |
| `checks.movement.tolerance` | `1.16` | Base multiplier applied to simulated legal horizontal travel. |
| `checks.movement.evidence-scale` | `2.4` | Scales excess movement ratio into evidence. |
| `checks.movement.baseline-admission-ratio` | `1.0` | Maximum clean ratio admitted into the player movement baseline. |

### Click-pattern check

| Key | Default | Description |
| --- | ---: | --- |
| `checks.click-pattern.enabled` | `true` | Enables click-pattern evaluation. |
| `checks.click-pattern.minimum-samples` | `25` | Required click intervals before evaluation begins. |
| `checks.click-pattern.maximum-cps` | `18.0` | CPS at or below this value is considered clean. |
| `checks.click-pattern.minimum-variance` | `5.5` | Minimum expected click interval standard deviation, in milliseconds. |
| `checks.click-pattern.evidence-scale` | `1.5` | Scales high-rate, low-deviation timing into evidence. |

### Reach check

| Key | Default | Description |
| --- | ---: | --- |
| `checks.reach.enabled` | `true` | Enables reach validation. |
| `checks.reach.base-reach` | `3.05` | Base legal eye-to-hitbox distance, in blocks. |
| `checks.reach.latency-compensation-per-ms` | `0.0025` | Additional reach allowance per millisecond of player ping. |
| `checks.reach.evidence-scale` | `2.0` | Scales reach excess into evidence. |
| `checks.reach.baseline-admission-margin` | `0.0` | Extra margin for admitting clean reach values into history. |

The `messages` section controls all player-facing administrative messages and supports legacy `&` color codes.

## Commands

All commands require `sentinelcore.admin`.

| Command | Description |
| --- | --- |
| `/ac [player]` | Opens the profile GUI for the specified player or the sender. |
| `/ac gui [player]` | Alias for opening the profile GUI. |
| `/ac inventory [player]` | Alias for opening the profile GUI. |
| `/ac alerts` | Toggles the sender’s staff alerts. |
| `/ac verbose` | Alias for `/ac alerts`. |
| `/ac debug` | Toggles the sender’s debug state. |
| `/ac reload` | Reloads configuration and re-enables registered checks. |
| `/ac profile [player]` | Prints profile scores and total violations. |
| `/ac check [checkId]` | Lists registered checks or verifies a check ID. |
| `/ac logs` | Shows up to ten recent staff alerts. |
| `/ac bypass <player>` | Toggles the target player’s in-memory bypass state. |

## Permissions

| Permission | Default | Description |
| --- | --- | --- |
| `sentinelcore.admin` | OP | Grants access to all `/ac` administrative commands. |
| `sentinelcore.alerts` | OP | Allows a player to receive SentinelCore staff alerts. |
| `sentinelcore.bypass` | False | Automatically exempts a player from SentinelCore checks. |

## Developer integration

SentinelCore does not currently publish a stable external developer API. Internal extension points include:

- `AntiCheatCheck` for custom check lifecycle implementations.
- `AbstractEvidenceCheck` for checks that use the project’s evidence-state template.
- `CheckSample` for compact observation types.
- `CheckRegistry#register(AbstractEvidenceCheck)` for registering an evidence check.

Treat these internal types as unstable until a dedicated, versioned API module is released.

## Performance goals

SentinelCore is designed to keep per-observation work bounded:

- Fixed-capacity primitive numerical windows avoid collection churn.
- Check state is per-player and per-check.
- Alert history is bounded.
- Detection uses Paper events and avoids NMS, reflection, packet libraries, and synchronous persistence.
- Uncertain game states are exempted rather than subjected to expensive speculative processing.

Production deployments should monitor TPS, GC behavior, and staff alerts when changing configuration or adding integrations.

## Compatibility

- **Server software:** Paper, Purpur, Spigot, and Bukkit.
- **Minecraft versions:** 1.17.x through 1.21.x, built against `spigot-api` 1.17.1 so newer-only API can't silently slip in and break the older end of the range.
- **Java:** 17 or newer.
- **Minecraft clients:** determined by the server's supported protocol range.
- **Folia:** not currently supported or validated.

## Screenshots

Screenshots are maintained in [`docs/screenshots`](docs/screenshots). Add operational screenshots when publishing a release.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for development standards and pull-request requirements.

## Security and support

- Security and bypass reports: [SECURITY.md](SECURITY.md)
- Operational support: [SUPPORT.md](SUPPORT.md)
- Common questions: [FAQ.md](FAQ.md)
- Future direction: [ROADMAP.md](ROADMAP.md)

## License

A license has not yet been selected. No usage, redistribution, or contribution license is granted until the project owner adds a `LICENSE` file.

## Credits

Created by Skripted.  
Developed and maintained by Skripted.