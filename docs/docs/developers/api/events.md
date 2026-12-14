# Events

NavAuth posts its events on its own event bus, not on Velocity's. Listener methods use
`pl.spcode.navauth.api.event.Subscribe`.

## Registering event listeners

Access the event bus via `NavAuthAPI.getInstance().getEventBus()` and register listener instances.

```java
public void registerListeners() {
  // get the NavAuth API instance
  var api = NavAuthAPI.getInstance();
  // access the event bus and register your listener
  api.getEventBus().register(new UserAuthenticatedListener());
}
```

```java
// make sure your class implements NavAuthEventListener
public class UserAuthenticatedListener implements NavAuthEventListener {

  // remember to use the pl.spcode.navauth.api.event.Subscribe annotation
  @Subscribe
  public void onUserAuthenticatedEvent(UserAuthenticatedEvent event) {
    // ...
  }
}
```

## Player UUIDs

NavAuth sets the UUID and name that backend servers see. For an existing account it is the
account's UUID. For a new player it can change until they have an account: a new cracked player who
takes the name of a renamed account gets a random UUID on every join until they register.

::: warning Save player data only after login
Key data by UUID only after `UserAuthenticatedEvent`. Before that the player is not logged in yet,
and a new player's UUID may not be the one their account gets.
:::

## Main events

| Event | When |
| --- | --- |
| `UserAuthenticatedEvent` | A player is logged in: password login, registration or premium auto-login |
| `PreAuthSessionEvent` | A player joined, before NavAuth logs them in. Lets your plugin hold them ([Holding players before login](./pre-auth-hold.md)) |
| `UserPremiumMigrationEvent`, `UserNonPremiumMigrationEvent`, `UserUsernameMigrationEvent` | An account became premium or cracked, or its name changed |
| `AuthenticatedInitialServerEvent`, `UnauthenticatedInitialLimboEvent` | NavAuth picks the server for a logged-in player or the limbo for one who is not logged in. You can change it |

## All events

If you want to check what events are available in the API,
visit the [Javadoc](https://navio1430.github.io/NavAuth/javadoc/) for the `navauth-api` module.
