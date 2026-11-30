MultiMCSync — Minecraft 26.2 / Fabric
=====================================

This is a 26.2-targeted PORT SCAFFOLD, not a finished playable mod/JAR.

Build target:
- Minecraft 26.2
- Fabric Loader 0.19.3
- Fabric API 0.161.0+26.2
- Fabric Loom 1.17.13
- Gradle 9.5.1
- Java 25

Intended use:
1. You launch every Minecraft instance manually and sign in yourself.
2. Install this mod in every instance.
3. Press F6 in the leader window; follower windows should join the local sync session.
4. F6 again stops the session.

Current implementation status:
- F6 key is registered.
- A localhost TCP host/follower transport is scaffolded (port 39126).
- Leader state sampling is scaffolded for movement, jump, sneak, sprint, attack,
  use, inventory, drop, hotbar keys, and player yaw/pitch.
- Follower-side key injection is NOT implemented yet.
- Chat/command forwarding is NOT implemented yet.
- Mouse clicks, inventory drag/drop, text entry, and GUI interactions are NOT implemented yet.
- The transport currently needs role-toggle wiring and runtime/build verification.

Therefore this archive must not be installed as if it were a completed mod.
It is the version-correct starting project for the 26.2 port. A successful
Gradle build and in-game multi-instance test are still required before a JAR
can honestly be called ready.

Security:
- Networking binds to loopback only (127.0.0.1); it is not exposed to LAN.
- The mod does not store or transmit Microsoft passwords and does not solve CAPTCHAs.
