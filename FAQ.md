# Frequently Asked Questions

## Does SentinelCore punish players automatically?

No. The current punishment service emits staff alerts after accumulated confidence and violation thresholds are met. It does not kick, ban, or otherwise punish players.

## Does SentinelCore require PacketEvents?

No, it's a soft dependency. SentinelCore's movement analysis and knockback sync run on raw packets via PacketEvents; if it isn't installed, those features degrade gracefully (movement analysis is disabled, knockback sync falls back to a fixed ping-derived delay) while the rest of the plugin continues to run on Paper events and Paper APIs.

## Which Minecraft and Java versions are required?

The project builds with Java 21 and targets Paper API 1.21.1. Use a matching Paper server build.

## Why did a player not trigger a check?

Checks intentionally reduce confidence or exempt players during uncertain conditions such as low TPS, teleports, respawns, vehicles, and long movement sample gaps. This prioritizes player safety over flag volume.

## How do staff receive alerts?

Grant `sentinelcore.alerts`, then enable personal alerts with `/ac alerts`.

## How do I exempt a player?

Grant the player `sentinelcore.bypass`, or use `/ac bypass <player>` as an administrator to toggle an in-memory bypass state.

## Can I reload the configuration?

Yes. Run `/ac reload`. This reloads the configuration and re-enables registered checks.

