# SentinelCore Roadmap

This roadmap describes engineering directions rather than release commitments.

## Detection platform

- Expand cross-check evidence correlation.
- Improve environmental movement simulation and uncertainty modeling.
- Add richer historical analysis for combat and interaction streams.
- Establish reproducible replay-oriented validation inputs.
- Introduce deterministic unit and integration coverage for mathematical components.

## Operations

- Add structured diagnostics suitable for production incident analysis.
- Develop non-blocking persistence options only where operationally justified.
- Improve configuration validation and migration support.
- Add observability without placing material work on the server thread.

## Compatibility

- Track supported Paper releases and Paper API changes.
- Preserve compatibility-conscious implementations that avoid NMS where Paper APIs suffice.
- Evaluate Folia support only with an explicit threading model and validated test coverage.