# User Lookup

## Lookup user profile
You can inspect the user profile using [/lookup profile](/general/commands.html#lookup-profile) command.

The command needs the `navauth.admin.playerlookup` permission. Only players can run it, not the
console.

It shows the username, premium status, UUID, Mojang UUID and whether a password and 2FA are set.
On a network with several proxies and no Redis, a change made on another proxy can take up to a
few seconds to show here ([caching and Redis](/configuration/caching-and-redis)).

> [!NOTE]
> The screenshot below is from an older version and still shows a "Last IP" line. NavAuth no
> longer stores IP addresses, so the profile shows no IP.

![profile](../public/lookup/profile.webp)
