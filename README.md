# Epitaph — NeoForge 1.21.1 port

A standalone NeoForge 1.21.1 port of Paulem79's Epitaph. It reuses the original `common` timeline/recording/playback code and replaces the Fabric runtime with NeoForge events.

## Build

- Java 21 is required.
- Windows: `gradlew.bat build`
- Linux/macOS: `./gradlew build`
- Output: `build/libs/Epitaph-NeoForge-1.21.1-1.0.0-neoforge.1.21.1.jar`

The first build needs internet access so Gradle can download Gradle, NeoForge and the dependencies.

## Simple Voice Chat

Simple Voice Chat is optional. The integration is compiled against `voicechat-api:2.7.0` and exposed through the `@ForgeVoicechatPlugin` annotation used by the NeoForge build of Simple Voice Chat. Install the matching Simple Voice Chat 1.21.1 mod separately to enable voice recording/playback. Epitaph itself does not require Voice Chat to start.

## Cross-mod compatibility

The port does not depend on individual content mods. It records Minecraft-level block states and item stacks through registry-aware codecs, listens to general NeoForge gameplay events, and snapshots inventories through either vanilla `Container` or the NeoForge `Capabilities.ItemHandler.BLOCK` capability. This covers many modded blocks/items without per-mod integrations.

There is no honest way to promise compatibility with literally every mod: blocks that keep important state outside their block state, `Container`, or item-handler capability need their own adapter. Fluid/energy capabilities and arbitrary machine internals are not currently snapshotted.

## Echo entity on 1.21.1

Minecraft 1.21.1 predates the newer `Mannequin` entity. The echo implementation therefore uses a NeoForge `FakePlayer` (a `ServerPlayer`) instead of an `ArmorStand`. This provides a player profile/skin, player equipment slots, player-sized hitbox, and native player pose handling. Echoes are inserted through the server-level player insertion path and their profile information is sent to clients before entity tracking begins.

This implementation still needs an in-game multiplayer validation pass. In particular, verify client-side player-info/skin handling, tab-list visibility, dimension changes, and cleanup on server shutdown. Fake players are not ordinary connected players, so compatibility with mods that assume every `ServerPlayer` has a real network connection or a PlayerList entry cannot be guaranteed.

## Provenance

Based on the upstream Epitaph source supplied for this port. Original license is included in `LICENSE`.
