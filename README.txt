# MultiMCSync — Minecraft 26.2 Fabric

Client-side input synchronization between Minecraft instances running on the same computer.

## Controls

1. Start the main Minecraft instance and join a world/server.
2. Press F6 in the main instance. It becomes the host.
3. Start each additional Minecraft instance, join the same server, and press F6 in each one. They connect as followers.
4. Press F6 again in an instance to stop synchronization for that instance.

The host sends its view direction and these controls to followers: WASD, jump, sneak, sprint, attack, use item, inventory, drop, and hotbar slots 1–9.

## Important

- Log in manually in every Minecraft instance. This mod does not handle passwords, account creation, or CAPTCHA.
- The connection listens only on 127.0.0.1 and is not exposed to the network.
- Outgoing chat messages and commands from the host are forwarded to connected followers. Each follower sends them using its own logged-in account. Mouse cursor movement and GUI clicks are not synchronized.
- Join the same server/world manually in every instance before enabling sync.
- Start the host before enabling followers.
- Target: Minecraft 26.2, Fabric Loader 0.19.3, Fabric API 0.161.0+26.2, Java 25.

GitHub Actions builds the JAR on every push to main and publishes it in Releases.


Build automation was added in `.github/workflows/build.yml`.
