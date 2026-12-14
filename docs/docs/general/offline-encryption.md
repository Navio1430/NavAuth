# Offline encryption

A premium player's connection is always encrypted: the login with Mojang sets up a secret key, and
everything after it travels scrambled. A cracked (offline) player's connection is not. Their
passwords (`/login`, `/register`, `/changepassword`), their 2FA codes and their chat cross the
network as plain text. Anyone who can watch the traffic, for example on a shared Wi-Fi, can read
them.

Since Minecraft 1.20.5 a server can ask the game to encrypt the connection without Mojang. With
offline encryption switched on, NavAuth does this for every cracked player whose game supports it.

Example: Alex plays with an offline launcher on Minecraft 1.21.4 in a café. Without offline
encryption, anyone on the café Wi-Fi with a packet sniffer can see `/login hunter2`. With it, Alex's
game and the proxy agree on a secret key while he joins, and the café sees only scrambled bytes.

## What it protects, and what not

- **It protects** what cracked players type and read (passwords, 2FA codes, chat, commands)
  against people who can only **read** the traffic.
- **It does not prove who a player is.** A cracked player still logs in with a password. An
  encrypted cracked player is never treated as premium, never logged in automatically and never
  gets a premium account.
- **It does not stop an attacker who can change the traffic** (for example a hacked router). Such
  an attacker can answer in the player's place. Premium players are protected against this by
  Mojang's login, cracked players are not. Never tell players that it is as safe as a premium
  account.
- The connections between the proxy and your backend servers are not encrypted by Minecraft, with
  or without this feature. Keep them in a private network.

## Enabling it

Offline encryption is on by default, also after an update from an older NavAuth. It is set in
`config.yml`:

```yml
offlineEncryptionConfig:
  enabled: true
```

`enabled: false` switches it off. Restart the proxy to apply a change (`/navauth reload` does not
apply it). With it on, the log shows:

```
Offline encryption enabled: cracked players on Minecraft 1.20.5 to 26.4 get an encrypted connection
```

On a Velocity build without Minecraft 26.4 support the line says `1.20.5 to 26.3`, and a second
line says that 26.4 players join without offline encryption ([why](#minecraft-26-4)).

## Which players are encrypted

| Player | Connection |
| --- | --- |
| premium, any version | encrypted by the Mojang login, as always |
| cracked, Minecraft 1.20.5 to 26.3 | encrypted by NavAuth |
| cracked, Minecraft 26.4 | encrypted by NavAuth, on a Velocity build that supports 26.4 ([26.4](#minecraft-26-4)) |
| cracked, older than 1.20.5 | not encrypted: these versions cannot do it ([why](#why-only-1-20-5-and-newer)). They join as before |
| cracked, a version newer than this NavAuth knows | not encrypted until a NavAuth update adds the version |
| cracked, version translated by ViaVersion on the proxy | not encrypted ([ViaVersion](#viaversion)) |

A player who is not encrypted joins exactly as without the feature. Nobody is locked out because
the feature is on.

### Why only 1.20.5 and newer

Offline encryption works only for cracked players on Minecraft **1.20.5 or newer** (1.20.6 too,
which speaks the same protocol). This is a limit of the game, not of NavAuth:

- When a server asks a game older than 1.20.5 to encrypt the connection, the game always contacts
  Mojang first to prove the account. A cracked account cannot pass that check, so the game would
  refuse to join. NavAuth never asks these versions; they join unencrypted as before.
- Since 1.20.5 the server's request can say "do not contact Mojang". The game then sets up the
  secret key with the proxy alone, which is what NavAuth uses.

On Minecraft 1.20.5 to 26.1 an encrypted cracked player also sees player heads in the tab list,
because these versions show heads on encrypted connections. Newer versions do not.

### Minecraft 26.4

Minecraft 26.4 changed how the game and the server agree on the secret key: a new key exchange
replaces the old one. The request can still say "do not contact Mojang", so NavAuth encrypts 26.4
players too, with the new exchange. What it protects, and what not, stays the same.

It uses the new exchange of Velocity itself, so it needs a Velocity build that supports Minecraft
26.4: Velocity 4.4.0 or newer (4.3.2 snapshot builds from build 59 work too). On an older Velocity
build, 26.4 players join unencrypted and the startup log says so once; players on 1.20.5 to 26.3
are encrypted as before.

With [PacketEvents](https://modrinth.com/plugin/packetevents) installed (NavAuth uses it for the 2FA
QR map), PacketEvents must support Minecraft 26.4 too: version 2.15.0 or newer. An older
PacketEvents cannot pass on the packet that switches encryption on, so NavAuth does not encrypt
26.4 players with it: they join unencrypted, and the startup log says why:

```
Minecraft 26.4 players join without offline encryption: PacketEvents 2.14.0 does not support Minecraft 26.4; update PacketEvents (2.15.0 or newer)
```

An older PacketEvents can also break 26.4 logins in general, premium ones included, because
Velocity sends the same packet to them. Update PacketEvents before players use 26.4.

## Notices on join

While offline encryption is on, every player gets one notice when they join (on their first
server). Both are in `messages.yml`, in the `multification` section:

```yml
connectionEncryptedInfo: <green>Your connection to this server is encrypted.</green>
connectionNotEncryptedInfo: <yellow>Your connection to this server is not encrypted. Use Minecraft 1.20.5 or newer to keep your password private.</yellow>
```

- `connectionEncryptedInfo` goes to every player whose connection is encrypted: premium players
  and encrypted cracked players.
- `connectionNotEncryptedInfo` goes to everyone else.
- Both are [notices](/configuration/multification): chat, title, action bar, sound and more.
- An empty notice (`''`) is not sent.
- `/navauth reload` applies changed texts.

While offline encryption is off, neither notice is sent.

## When encryption fails

A cracked player whose game does not answer within 10 seconds, or answers wrongly, is disconnected
with `offlineEncryptionFailedKickMessage` from `messages.yml`:

```yml
offlineEncryptionFailedKickMessage: <red>Could not set up an encrypted connection. Please try again.</red>
```

Most games show a connection error instead of this text, because they have already switched to
encryption. The log has one line with the player's name, their protocol version and the reason:

```
Offline encryption failed for Alex (protocol 769): wrong verify token
```

NavAuth never lets such a player in unencrypted. Anybody on the player's network could cause the
failure on purpose and then read the next join.

**A player is disconnected on every join:** their game (for example a modified client) claims to be
1.20.5 or newer but cannot encrypt without Mojang. Ask them to use the normal game or another
launcher, or switch offline encryption off.

## ViaVersion

With [ViaVersion](https://modrinth.com/plugin/viaversion) (and its add-ons) on the proxy, players
whose game version ViaVersion translates are not encrypted and get the "not encrypted" notice.
Players whose version the proxy supports by itself are encrypted as usual. ViaVersion on the
backend servers changes nothing.

## Velocity updates

Offline encryption uses parts of Velocity that are not a public API. If a Velocity update changes
them, NavAuth logs a warning at startup that names what is missing, and every player joins
unencrypted, as without the feature. Logins keep working. Update NavAuth to get encryption back.
A Velocity build without Minecraft 26.4 support only leaves 26.4 players unencrypted
([26.4](#minecraft-26-4)).

## Other plugins

- **Do not combine it with another plugin that encrypts offline players.** A game that is asked
  twice cannot join.
- A plugin that takes "the connection is encrypted" as "the player is premium" would take
  encrypted cracked players for premium. Plugins should use Velocity's online mode flag of the
  player, or NavAuth's API.
- A protection in front of the proxy that checks Minecraft traffic must allow the encryption step
  for cracked players too (it already sees it for premium players).

## Performance

Encrypted cracked players use the same cipher as premium players. Their login takes one more round
trip between the game and the proxy (two on Minecraft 26.4).
