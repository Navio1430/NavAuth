# Holding players before login

A plugin that must check a player first, for example an antibot check on the limbo, can hold the
player before NavAuth marks them as logged in. A held player is sent to a limbo server as usual.

- **Cracked player** (and a premium player with 2FA): NavAuth stays silent while held. There is no
  login time limit and no prompt, and `/login`, `/2fa` and `/register` answer with
  `cantUseThisCommandNowError` ("Can't use this command right now."). After the release the normal login or registration starts with its
  full time limit. The player is logged in (`UserAuthenticatedEvent`) when it succeeds.
- **Premium player**: Mojang has already verified the player when they join, but NavAuth does not
  mark them as logged in while held. After the release the player is logged in
  (`UserAuthenticatedEvent`) and sent on to the initial server.

## The player in the event

`event.getPlayer()` already has the UUID and name NavAuth gives this connection: the ones backend
servers will see. For an existing account they are final. For a new player the UUID is final only
once their account exists:

- **Existing account:** the account's UUID and name, as NavAuth stored them.
- **New premium player:** the Mojang UUID, which is also the UUID of the account NavAuth has just
  stored.
- **New cracked player:** the offline UUID of the name. NavAuth gives the account this UUID when the
  player registers. One exception: a cracked account registered as `PlayerA` was renamed to
  `PlayerB` and kept its UUID. A new player who joins as `PlayerA` gets a new random UUID instead,
  never `PlayerB`'s, and keeps it when they register.
- A connection NavAuth refuses is disconnected before the event. Your plugin never sees it.

A cracked player has **not proven** who they are yet: the password comes after your hold. Treat the
UUID as the account the player claims, not as proof. Save data that matters for the account only
after `UserAuthenticatedEvent`. A premium player was already verified by Mojang.

::: warning Do not save data of new players by UUID before they log in
A new player's UUID is only final once their account exists. Until a new cracked player registers,
their UUID may be a random one that changes on every join (see the exception above). Keep what your
check needs in memory for that connection (for example the result of an antibot check), and save
anything per player only after `UserAuthenticatedEvent`.
:::

## Holding a player

Subscribe to `PreAuthSessionEvent` and take the hold **inside the listener**: NavAuth posts the
event when the player joins the proxy, before it starts anything, and refuses holds once every
listener returned. Run the check itself elsewhere and keep the listener fast.

Use `holdUntil(reason, check)` with your check's `CompletionStage<AuthHoldResult>`. NavAuth ends
the hold when the check completes, whatever happens to it, so a bug in your check never leaves a
player waiting:

| The check completes with | NavAuth |
| --- | --- |
| `AuthHoldResult.release()` | releases the hold |
| `AuthHoldResult.deny(reason)` | disconnects the player with your reason |
| an exception, a cancel or `null` | disconnects the player with `preAuthHoldFailedError` and logs the exception |

`hold(reason)` returns a hold you release or deny yourself later. Then every path of your code,
errors included, must end it. If your listener throws after taking a hold, NavAuth denies that hold
the same way.

## The flow

```mermaid
flowchart TD
  subgraph premium ["Premium player"]
    direction TB
    P1["Joins the proxy"] --> P2["Mojang verifies the player<br/>(new account stored)"]
    P2 --> P3{{"PreAuthSessionEvent<br/>holdUntil(reason, check)"}}
    P3 -- "held, on the limbo" --> P5["Your plugin's check"]
    P5 -- "release" --> P6["Logged in<br/>UserAuthenticatedEvent"]
    P5 -. "deny, error or timeout" .-> PX["Disconnected"]
    P6 --> P7["Initial server"]
  end

  subgraph cracked ["Cracked player (or premium with 2FA)"]
    direction TB
    C1["Joins the proxy"] --> C2["Login or registration<br/>prepared, not started"]
    C2 --> C3{{"PreAuthSessionEvent<br/>holdUntil(reason, check)"}}
    C3 -- "held, on the limbo" --> C5["Your plugin's check"]
    C5 -- "release" --> C6["Login or registration<br/>full time limit"]
    C5 -. "deny, error or timeout" .-> CX["Disconnected"]
    C6 --> C7["/login or /register succeeds<br/>UserAuthenticatedEvent"]
    C7 --> C8["Initial server"]
  end

  classDef hold fill:#e0e7ff,stroke:#4f46e5,color:#18181b
  classDef done fill:#dcfce7,stroke:#15803d,color:#18181b
  classDef kick fill:#fee2e2,stroke:#b91c1c,color:#18181b
  class C3,C5,P3,P5 hold
  class C7,P6 done
  class CX,PX kick
```

Without a hold NavAuth goes on at once: the login starts, or a premium player is logged in. A
timeout is `maxPreAuthHold` passing while the player is still held.

## Example

```java
public class MyCheckListener implements NavAuthEventListener {

  @Subscribe
  public void onPreAuthSession(PreAuthSessionEvent event) {
    // event.getSessionType(): LOGIN, REGISTER or PREMIUM (logged in once released)
    // myCheck.start returns a CompletableFuture<Boolean> that completes when the check is done
    event.holdUntil("MyPlugin", myCheck.start(event.getPlayer()).thenApply(passed -> passed
        ? AuthHoldResult.release() // login/registration starts, or a premium player is logged in
        : AuthHoldResult.deny(Component.text("Verification failed"))));
  }
}
```

## Rules

- Several plugins may hold the same player. NavAuth continues when every hold is released **and**
  the player is connected to a limbo server, so releasing early is fine.
- `deny(reason)` disconnects the player with your reason and ends every other hold.
- A player whose holds are neither released nor denied within `maxPreAuthHold` (`general.yml`,
  60 s by default) is disconnected with `preAuthHoldTimeoutError`. This also ends a check that
  never completes.
- While not logged in, a held player stays on the limbo: NavAuth refuses moves to other servers
  (commands, other plugins' connection requests) and the player stays where they are.
- `release()`, `deny()` and `isActive()` are thread-safe. Calls on a hold that already ended do
  nothing. If the player leaves, every hold ends.
