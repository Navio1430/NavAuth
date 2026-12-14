# Offline encryption

With `offlineEncryptionConfig.enabled: true` (`config.yml`), NavAuth encrypts the connections of cracked
(offline-mode) players whose client is Minecraft 1.20.5 to 26.4: during the login it sends its own
Encryption Request with the 1.20.5 "authenticate" flag set to `false`, so a vanilla client sets up
the usual AES/CFB8 cipher without asking Mojang. 1.20.5–26.3 use the RSA exchange; 26.4 (protocol
778) uses 26.4's X25519 key exchange, through Velocity's own implementation, and only on a Velocity
build that has it ([26.4 key exchange](#minecraft-26-4-key-exchange)). Every player then gets a notice on join saying
whether their connection is encrypted. **The cipher is never identity:** an encrypted cracked
connection stays offline in every way NavAuth's login looks at ([security.md](security.md)).

User docs: `docs/docs/general/offline-encryption.md`.

## Where it lives

| Path | What |
| --- | --- |
| `common/config/OfflineEncryptionConfig.kt` | section `offlineEncryptionConfig` of `config.yml`: `enabled` (default `true`, also for installs updated from a release without it; read at startup only) |
| `common/config/MessagesConfig.kt` | `offlineEncryptionFailedKickMessage`; `multification.connectionEncryptedInfo`, `connectionNotEncryptedInfo` |
| `velocity/module/OfflineEncryptionModule.kt` | provides the `OfflineEncryptionRuntime` singleton (`DISABLED` when `enabled: false`) |
| `velocity/infra/offlineencryption/OfflineEncryptionRuntime.kt` | startup: finds Velocity's internals, creates the first RSA key pair |
| `velocity/infra/offlineencryption/RotatingKeyPair.kt` | NavAuth's RSA key pair, replaced every hour; `RSA_KEY_BITS`, `LIFETIME` |
| `velocity/infra/offlineencryption/VelocityLoginInternals.kt`, `ReflectiveVelocityLoginInternals.kt` | everything NavAuth needs from Velocity's proxy classes, looked up by reflection with a self-check ([below](#velocity-internals)) |
| `velocity/infra/offlineencryption/EncryptionExchange.kt` | base of both exchanges on one channel: guards, Netty handler, request, timeout, end; `ExchangeResult` |
| `velocity/infra/offlineencryption/OfflineEncryptionExchange.kt` | the RSA exchange (1.20.5–26.3): request, answer; `HANDLER_NAME`, `TIMEOUT` of both |
| `velocity/infra/offlineencryption/OfflineKeyExchange.kt` | the 26.4 key exchange: request, answer, Apply Options, Options Applied |
| `velocity/infra/offlineencryption/VelocityKeyExchangeInternals.kt`, `ReflectiveVelocityKeyExchangeInternals.kt` | Velocity's 26.4 members, an optional second lookup with its own self-check |
| `velocity/infra/offlineencryption/PacketEventsCompatibility.kt` | whether an installed PacketEvents knows 26.4 (else the key exchange stays off) |
| `velocity/infra/offlineencryption/ClientVersionProbe.kt`, `ViaVersionProbe.kt` | the client's real version; with ViaVersion on the proxy, read from its handlers in the connection's pipeline by reflection |
| `velocity/application/offlineencryption/OfflineEncryptionPolicy.kt` | which connections are asked (pure function) |
| `velocity/application/offlineencryption/OfflineEncryptionService.kt` | runs the policy and the exchange, handles the result, picks the join notice |
| `velocity/listener/velocity/OfflineEncryptionListeners.kt` | `PermissionsSetupEvent` (`PostOrder.FIRST`) and `ServerPostConnectEvent` |
| `velocity/multification/BlankNotices.kt` | whether a `Notice` shows nothing (`''`, `[]`, `{}`, blank text lines) |
| `navauth-velocity/src/test/kotlin/unit/offlineencryption/` | tests ([TESTING.md](../TESTING.md) L70–L79, L81–L84, C40–C41, V30–V35); `fake/KeyExchangeKeys.kt` is a JDK-only 26.4 key exchange for the fake client and proxy, proven against vanilla's known answers (`KeyExchangeKeysTests`) |

## How it works

1. **Startup** (`enabled: true` only): `ReflectiveVelocityLoginInternals.find` looks up every
   member it needs; anything missing logs one WARN naming the member, and the runtime has no
   internals: nobody is asked, logins work unencrypted. Startup never fails because of this
   feature. Then the first RSA-1024 key pair is created (memory only; `RotatingKeyPair` replaces
   it once it is an hour old, when the next exchange starts; an exchange keeps the key it started
   with). Then `ReflectiveVelocityKeyExchangeInternals.find` looks up the 26.4 members: missing
   ones (always on Velocity 4.1.2) log one INFO line naming the member and leave
   `runtime.keyExchange` `null`, so only 26.4 players are skipped (the same when PacketEvents is
   installed without 26.4 support, see [Traps](#traps)); the "enabled" line says
   `1.20.5 to 26.4` or `1.20.5 to 26.3`. The client version probe is always `ViaVersionProbe`: it
   needs nothing at startup.
2. **PermissionsSetupEvent**, `PostOrder.FIRST`: the last login event before Velocity writes
   anything to the client (Set Compression comes after it), the online/offline decision is final,
   and the subject is the `ConnectedPlayer`, whose connection has a public getter. The listener
   returns `EventTask.resumeWhenComplete(future)`, so Velocity's login waits without blocking a
   thread.
3. **Policy** (`OfflineEncryptionPolicy.decide`), every point must hold, else `Skip` (DEBUG log,
   the player joins unencrypted): not `isOnlineMode`; NavAuth's handshake session exists with
   `requestedEncryptionType == NONE`; protocol 766–777 (`Ask(RSA)`) or 778 with the 26.4 internals
   found (`Ask(KEY_EXCHANGE)`); the probe reports `Native` with the protocol Velocity sees
   (`Translated` and `Unknown` skip; a probe that throws is `Unknown`).
4. **Exchange** (`EncryptionExchange.start`, both exchanges, on the channel's event loop). Guards, each
   giving `NotSent`: channel open, connection in `LOGIN`, Velocity's login session handler
   (`AuthSessionHandler`) active and still in its `START` state (Login Success not sent), no
   `cipher-decoder`, no `compression-decoder` (Velocity's login order changed), `handler` present,
   no exchange already running. Then the handler `navauth-offline-encryption` goes right before Velocity's `handler`,
   the 10 s timeout is scheduled and the RSA request (server id `""`, NavAuth's public key, 4 random
   bytes, authenticate = false) is written. An encoder that fails the write gives `NotSent` too.
5. **Answer**: the first Encryption Response is taken (released after use), every other packet
   goes on to Velocity unchanged and in order. Both fields are decrypted with
   `RSA/ECB/PKCS1Padding`, the token compared with `MessageDigest.isEqual`, the secret must be 16
   bytes; then Velocity's `enableEncryption(secret)` puts its own cipher (native where available)
   in front of the frame codecs and fires its "encryption enabled" pipeline event, exactly as for
   premium players. The secret array is zero-filled. The handler removes itself and cancels the
   timeout.
6. **Result** (`OfflineEncryptionService.end`): `Encrypted` and `Closed` (the client left) let the
   login go on. `NotSent`: unencrypted, WARN once per reason per start. `Failed` (wrong token,
   undecryptable answer, wrong secret length, timeout, `enableEncryption` threw, the handler
   removed by something else while the channel is open, an error while reading the answer; 26.4:
   see below): one INFO line
   with name, protocol and reason (WARN with the stack trace when there is a cause), then
   `disconnectIfActive(offlineEncryptionFailedKickMessage)`; the future completes only when the
   channel is closed, so Velocity never continues the login of a broken connection.
7. **26.4** (`OfflineKeyExchange`, same guards, handler, timeout and results): see
   [below](#minecraft-26-4-key-exchange).
8. **Join notice** (`ServerPostConnectEvent` with no previous server = first server of the join):
   only while `enabled: true`. Encrypted = `cipher-decoder` in the pipeline; without the
   internals, `isOnlineMode`. Premium players get `connectionEncryptedInfo` too. A blank notice
   (`BlankNotices`) is not sent: multification would send `''` as an empty chat line. Texts are
   read at send time, so `/navauth reload` applies.

## Minecraft 26.4 key exchange

26.4 replaced the RSA exchange (Encryption Request/Response keep their ids, `0x01`, with new
fields) and switches encryption on with two new login packets.

| Packet | 26.4 layout |
| --- | --- |
| Encryption Request (clientbound `0x01`) | `Long salt`, `String(20) serverId`, `byte[] publicKey` (X.509 X25519, 44 bytes), `Boolean authenticate`; no verify token |
| Encryption Response (serverbound `0x01`) | `byte[] publicKey` (the client's), 32 raw bytes `signature` |
| Apply Options (clientbound `0x06`) | `Byte` options: 1 = encryption, 2 = compression |
| Options Applied (serverbound `0x05`) | empty; the client's last unencrypted packet |

The keys: X25519 agreement, HKDF-SHA256 (salt = request salt + a fixed constant) into one AES key
per direction and two HMAC keys; info strings contain the server id ("a"), the Login Start name
("b") and, for the AES keys, the protocol number. The signature is an HMAC-SHA256 over protocol,
salt, the authenticate flag (1 = yes, 2 = no), both names and both public keys: no Mojang key and no
long-term server key. IVs come from a `java.util.Random` seeded with the signature's hash. The
cipher is still AES/CFB8, with a key and IV per direction. NavAuth does none of this itself:
`SessionKeyExchange.deriveServerSide(..., authenticate = false)` of Velocity does.

The exchange: request (server id `server`, a new X25519 pair and `SecureRandom` salt per exchange,
authenticate = false) → response: Velocity derives the keys with the **exact Login Start name**
(`AuthHandshakeSession.connUsername`, the PreLogin name; never `Player.username`, which
GameProfileRequest may change) and the client's protocol; `MessageDigest.isEqual` with the
signature; a bad key or signature is `Failed` (nothing more written) → Apply Options (encryption)
→ Options Applied, consumed by NavAuth's handler (Velocity's `AuthSessionHandler` has no handler
for it) → `enableEncryption(SessionKeys)`. A second response, Options Applied before Apply Options,
Apply Options that cannot be written, or the timeout: `Failed`. The 10 s timeout covers both round
trips.

## Velocity internals

NavAuth compiles against `velocity-api` only (the proxy jar is not published). These are looked up
by name; `VelocityClassNames` holds the class names (tests point them at fakes):

| Member | Used for |
| --- | --- |
| `proxy.connection.client.ConnectedPlayer#getConnection()` (return type must be the connection class) | the connection of the PermissionsSetup subject |
| `proxy.connection.MinecraftConnection#getChannel()` (must return Netty `Channel`), `getState()`, `enableEncryption(byte[])`, `getActiveSessionHandler()` | pipeline and event loop, the LOGIN guard, the cipher, the Login Success guard |
| `StateRegistry.LOGIN` (enum of `getState()`) | the LOGIN guard |
| `proxy.connection.client.AuthSessionHandler`, its private field `loginState` (enum `State`, constant `START`) | the Login Success guard: from 1.20.2 on the state stays LOGIN until the client acknowledges Login Success, so only this tells whether Velocity sent it |
| `proxy.network.Connections.HANDLER`, `CIPHER_DECODER`, `COMPRESSION_DECODER` | handler placement, guards, the notice |
| `proxy.protocol.packet.EncryptionRequestPacket()`, `setPublicKey`, `setVerifyToken`, private field `shouldAuthenticate` (boolean, no setter) | the request |
| `proxy.protocol.packet.EncryptionResponsePacket#getSharedSecret()`, `getVerifyToken()` (`byte[]`) | the answer |
| `ProtocolUtils$Direction.CLIENTBOUND`, `EncryptionRequestPacket#encode(ByteBuf, Direction, ProtocolVersion)` | self-check only |

**26.4 members** (optional, `ReflectiveVelocityKeyExchangeInternals`, present in Velocity 4.4.0
and in 4.3.2 snapshots from build 59; NavAuth compiles against `velocity-api` 4.1.2 and never
names `MINECRAFT_26_4`):

| Member | Used for |
| --- | --- |
| `ProtocolVersion.getProtocolVersion(778)` not `UNKNOWN` | the Velocity build knows 26.4 (checked first) |
| `proxy.crypto.SessionKeyExchange` static `generateKeyPair(SecureRandom)`, `parsePublicKey(byte[])`, `deriveServerSide(KeyPair, String, PublicKey, String, int, long, boolean)`; `SessionKeyExchange$SessionKeys#integrityDigest()` | keys and the expected signature |
| `MinecraftConnection#enableEncryption(SessionKeys)` | the cipher with a key and IV per direction |
| `EncryptionRequestPacket#setServerId`, `setPublicKey`, `setSalt(long)`, field `shouldAuthenticate` | the request |
| `EncryptionResponsePacket#getPublicKey()`, `getSignature()` | the answer |
| `ClientboundApplyOptionsPacket(byte)`, `ConnectionOptions.ENCRYPTION`, `ServerboundOptionsAppliedPacket` | Apply Options and its confirmation |

**Self-check:** a request is encoded for 1.20.5 with authenticate = false and with true; the last
byte must be `0` and `1`. The 26.4 lookup encodes a request for 26.4 and compares every byte
(salt, server id, key, flag `0`/`1`), and Apply Options must encode as `01`. A renamed field, or an encoder that ignores it, makes the lookup
`Missing` instead of sending requests that send cracked clients to Mojang.

Netty is `compileOnly` and `testImplementation` (`libs.netty.transport`, a 4.2 release like the
one Velocity bundles, see [build-and-release.md](build-and-release.md)); Velocity provides it at
runtime and it is never shaded or relocated. The Redis client runs on the same Netty for that
reason: a relocation of `io.netty` for it would rename this feature's references too.

## ViaVersion

With ViaVersion on the proxy, Velocity sees the version ViaVersion shows it: a client newer than
Velocity's newest version appears as that version, an old one as a supported one. Asking a
translated client is unsafe. ViaVersion injects its codecs into every client connection at the
handshake: `via-decoder` before `minecraft-decoder`, `via-encoder` before `minecraft-encoder`
(`ViaInjector` default names). Both carry the connection's `UserConnection`: `connection()` of
the API interface `ViaChannelHandler` in current releases, a private field (`info`) in older ones.
`ViaVersionProbe` finds these handlers by name or by a class or interface in `com.viaversion.`
(a fork that renames them), reads `getProtocolInfo()` and compares the client and server
versions (`protocolVersion().getVersion()`, else the `int` getters). No such handler: `Native`
(Velocity's version). Equal and equal to Velocity's protocol: `Native`; different: `Translated`;
a handler it cannot read, versions not set or any error: `Unknown`, never asked. Reflection
members are cached per handler class (`ClassValue`).

## Values

| Value | Where | Why |
| --- | --- | --- |
| protocols 766–777 (1.20.5 – 26.3), RSA | `OfflineEncryptionPolicy.FIRST_PROTOCOL`, `LAST_PROTOCOL` | 1.20.5 added the authenticate flag |
| protocol 778 (26.4), key exchange | `OfflineEncryptionPolicy.KEY_EXCHANGE_PROTOCOL`, `ReflectiveVelocityKeyExchangeInternals.PROTOCOL` | 26.4 replaced RSA by a key exchange; a newer protocol or a snapshot (`0x40000000` + n) may change it again, so it is added only by a release that supports it |
| server id `server` | `OfflineKeyExchange.SERVER_ID` | what vanilla and Velocity send; part of the keys, never sent to Mojang |
| RSA-1024 | `RotatingKeyPair.RSA_KEY_BITS` | as Velocity and vanilla: Velocity reads at most 128 bytes per encrypted field of the answer |
| a new key pair every hour | `RotatingKeyPair.LIFETIME` | the exchange decrypts what anyone sends with PKCS#1 v1.5 padding; one key for the whole uptime would give an attacker unlimited time to probe it. A new key costs one key generation on an event thread per hour |
| 10 s | `OfflineEncryptionExchange.TIMEOUT` | below the 15 s handshake session (`AuthHandshakeSessionService.SESSION_TTL`) and Velocity's 30 s read timeout; a client answers within one round trip |
| 4-byte token, 16-byte secret | `VERIFY_TOKEN_LENGTH`, `SHARED_SECRET_LENGTH` | as vanilla; AES-128 key and IV |

## Rules

- **The cipher is not identity.** Only `OfflineEncryptionService.isConnectionEncrypted` (the join
  notice) reads it. No identity check, auto-login, premium account, rename, 2FA rule,
  `InvalidSessionCacheService` or API answer may use it; premium stays "Mojang-verified,
  `isOnlineMode`".
- **Never ask a connection Velocity encrypts itself, and never ask twice:** a vanilla client fails
  a second Encryption Request on every attempt. Premium handshakes and online connections are
  always skipped; the `cipher-decoder` guard catches anything else.
- **Never ask a client that cannot answer.** A client older than 1.20.5 ignores the flag, goes to
  Mojang and fails: a lock-out. Use the real client version; when in doubt, skip.
- **Doubt before sending → do not send; failure after sending → disconnect.** No unencrypted
  fallback or retry after a request: the client has switched (or is switching) its cipher, and a
  retry that anyone on the player's network could trigger would be a downgrade.
- **Nothing between the request and the cipher.** A packet written to the client in between
  arrives after the client switched and breaks the connection. Velocity writes nothing during
  PermissionsSetup. On 26.4 the only packet in between is Apply Options; nothing at all between
  Apply Options and Options Applied, and the cipher goes on while Options Applied is read (the
  client sends nothing behind it, so no encrypted bytes wait in the frame decoder).
- **26.4 keys use the Login Start name and the client's protocol.** Another name (a profile
  changed by another plugin, another letter case) gives another signature and a refused player.
- **No blocking, no leaks:** RSA and X25519 work runs on the channel's event loop, as Velocity's own for
  premium logins; handler and timeout belong to the channel (removed when the exchange ends or the
  channel closes). No map keyed by players.
- **Privacy:** never log the token, the secret or keys. The key pair is never written and is
  replaced every hour.
- **Velocity internals are reached only through `VelocityLoginInternals`.** A new member goes into
  `ReflectiveVelocityLoginInternals.find` with its own `step`, so a missing one is named in the
  WARN.

## Traps

- **Re-check after every Velocity update:** run the real-jar test
  (`./gradlew :navauth-velocity:test --tests 'unit.offlineencryption.*' -PvelocityJar=<velocity.jar>`,
  [build-and-release.md](build-and-release.md)). It proves the members exist and that Velocity's
  own codecs and cipher agree with a byte-level 1.21.4 client. The login order (PermissionsSetup
  before Set Compression) is guarded by the `compression-decoder` check, which turns a change into
  `NotSent` warnings instead of broken logins.
- The real-jar test loads Velocity's classes into the test JVM: it points log4j at a console-only
  configuration, otherwise Velocity's `log4j2.xml` writes `logs/latest.log` into the module folder.
- `getDeclaredField("shouldAuthenticate")` does not see superclass fields; test fakes that need it
  declare their own.
- **ViaVersion's connection list is useless here:** `ConnectionManager.getConnections()` gets a
  connection only at Login Success (`onLoginSuccess`), after PermissionsSetup. Read the
  connection's own pipeline. Test fakes must not offer a connection before login either.
- The real-jar test makes Velocity's `AuthSessionHandler` without its constructor
  (`Unsafe.allocateInstance`) and sets its `loginState`, because the constructor needs a running
  proxy.
- `ServerPostConnectEvent.previousServer == null` is the only "first server of this join" signal;
  a player kept on the limbo and moved later gets no second notice.
- Another plugin that encrypts offline connections, or that decides "premium" by "encrypted", is
  incompatible (user docs say so).
- 26.4 (protocol 778) needs a Velocity build with 26.4 support (4.4.0 and 4.3.2 build 59 were
  checked).
  Velocity 4.1.2 has none: the 26.4 lookup is `Missing` at its first step, 26.4 clients (which
  cannot connect to it anyway) are never asked, and RSA works unchanged. Run the real-jar test with
  both a 26.4 build and 4.1.2 after a change here.
- **PacketEvents without 26.4 breaks Apply Options.** PacketEvents' encoder handles every packet
  the proxy writes; 2.14.0 cannot map login packet `0x06` and fails the write with
  `EncoderException: PacketProcessException: Failed to map the Packet ID 6 to a PacketType constant. Bound: CLIENT, Connection state: LOGIN, Server version: 26.3`
  (from its `PacketEventsEncoder`, reached from `OfflineKeyExchange.answer`): every 26.4 exchange
  would fail closed. So `OfflineEncryptionRuntime.start` asks `PacketEventsCompatibility` when the
  plugin `packetevents` is installed: PacketEvents' own `ClientVersion.getById(778)` (by name, in
  the plugin's class loader) must return a version whose `getProtocolVersion()` is 778. Releases
  without 26.4 clamp newer numbers to their newest version (2.14.0: 777); 2.15.0 added `V_26_4`.
  Otherwise, or when the check throws, the key exchange is off as on a Velocity without 26.4, with
  one INFO line. Velocity's own premium 26.4 login writes the same packet, so an old PacketEvents
  can break those too.
- The real-jar test runs the 26.4 cases only when the jar's `ProtocolVersion` knows 778
  (`-PvelocityJar` puts the jar first on the test class path).
- `javax.crypto.KDF` (HKDF) needs Java 25; Velocity's 26.4 key exchange and the test helper use it.

## Related

[login-flow.md](login-flow.md) · [security.md](security.md) ·
[configs-and-messages.md](configs-and-messages.md) · [build-and-release.md](build-and-release.md) ·
[../TESTING.md](../TESTING.md) (L70–L79, L81–L84, C40–C41, V30–V35)
