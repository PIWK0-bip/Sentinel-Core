# Contributing to SentinelCore

SentinelCore is maintained by Skripted. Contributions are welcome when they improve detection reliability, operational safety, performance, or maintainability.

## Before opening an issue

- Search existing issues and pull requests.
- Use the bug-report template for reproducible defects.
- Do not disclose exploitable bypass details in public issues. Follow [SECURITY.md](SECURITY.md) instead.

## Development environment

- Java 21
- Maven 3.9 or newer
- Paper 1.21.1-compatible development server

Build the project with:

```bash
mvn verify
```

## Engineering requirements

Every contribution must preserve the project’s detection-first approach:

- Prefer validated prediction, historical evidence, and adaptive models over isolated thresholds.
- Preserve buffer, decay, reward, confidence, and evidence accumulation semantics.
- Compensate for latency, server lag, teleports, vehicles, respawns, and world-state uncertainty where relevant.
- Keep Bukkit server-thread work short, allocation-conscious, and non-blocking.
- Avoid reflection and new dependencies unless their operational value is clear.
- Keep checks independently testable and narrowly focused.
- Update configuration and documentation when behavior changes.

## Pull requests

Keep pull requests focused. Include:

1. The problem and the behavioral change.
2. Reproduction or validation steps.
3. Detection-quality analysis for check changes.
4. Performance considerations for hot-path changes.
5. Configuration, command, permission, or compatibility changes.

All pull requests must pass the GitHub Actions build before review.