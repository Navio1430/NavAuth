| Event name                     | Priority order         |
| ------------------------------ | ---------------------- |
| CommandExecuteEvent            | LAST (priority -32768) |
| CommandExecuteEvent            | FIRST                  |
| PlayerAvailableCommandsEvent   | LAST (priority -32768) |
| PlayerChatEvent                | LAST (priority -32768) |
| PlayerChatEvent                | FIRST                  |
| DisconnectEvent                | NORMAL                 |
| PlayerChooseInitialServerEvent | LAST (priority -32768) |
| ServerPostConnectEvent         | NORMAL                 |
| ServerPreConnectEvent          | LAST (priority -32768) |
| GameProfileRequestEvent        | NORMAL                 |
| LoginEvent                     | LAST (priority -32768) |
| PostLoginEvent                 | FIRST                  |
| PreLoginEvent                  | LAST                   |
| PermissionsSetupEvent          | FIRST                  |
| ServerPostConnectEvent         | NORMAL                 |