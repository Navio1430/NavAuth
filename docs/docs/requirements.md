# Requirements

## What is required to run NavAuth?
- Velocity (preferably the newest versions)
- Limbo server e.g., NanoLimbo, PicoLimbo
- You can use [PicoLimbo velocity plugin](https://modrinth.com/plugin/picolimbo-java-wrapper) for simplicity.
- Optional: [PacketEvents](https://modrinth.com/plugin/packetevents) on the proxy, for the
  [2FA setup](/general/2fa#enabling-2fa) (players scan a QR code on a map).
- Only with the [standard jar](/general/standard-and-fat-jar): HTTPS access to Maven Central (or a mirror)
  on the first start and after updates.

::: danger
DO NOT USE NORMAL PAPER/LOBBY SERVER AS LIMBO. IT CAN CAUSE A MAJOR SECURITY ISSUE.
:::

## Modern forwarding is required
Please set **Velocity** forwarding to `MODERN`.
All backend servers must support `MODERN` forward too (**1.13.1+ only**).
