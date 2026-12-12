/*
 * NavAuth
 * Copyright © 2025 Oliwier Fijas (Navio1430)
 *
 * NavAuth is free software; You can redistribute it and/or modify it under the terms of:
 * the GNU Affero General Public License version 3 as published by the Free Software Foundation.
 *
 * NavAuth is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with NavAuth. If not, see <https://www.gnu.org/licenses/>
 * and navigate to version 3 of the GNU Affero General Public License.
 *
 */

package pl.spcode.navauth.common.config

import com.eternalcode.multification.notice.Notice
import eu.okaeri.configs.OkaeriConfig
import eu.okaeri.configs.annotation.Comment
import eu.okaeri.configs.annotation.Header
import pl.spcode.navauth.common.component.TextComponent

@Header(
  "NavAuth messages configuration",
  "This file contains all configurable messages and " + "notifications that are used in NavAuth.",
)
open class MessagesConfig : OkaeriConfig() {

  var supportFooter =
    TextComponent("<br><br><gray>For support please join our discord: https://dc.yourwebsite.net/")

  var invalidUsernameError = TextComponent("<red>Invalid username.")

  var usernameRequiredError =
    TextComponent(
      "<red>You're trying to join with the username: '%USERNAME%', but we expect it to be '%EXPECTED%'. " +
        "<br>Please change your username and try again."
    )

  var premiumUsernameRequiredError =
    TextComponent(
      "<red>You're trying to join with a premium username. Your current username is '%USERNAME%', but it must be '%EXPECTED%'. " +
        "<br>Please change your username and try again."
    )

  var usernameConflictError = TextComponent("<red>Premium and non-premium username CONFLICT!</red>")

  var usernameAlreadyTakenConflictError =
    TextComponent(
      "<red>Username '%USERNAME%' is already taken! Administrator needs to resolve the conflict.</red>"
    )

  @Comment(
    "Shown when a premium username now belongs to another Mojang account than the one stored",
    "(the previous owner renamed). The name is freed once the previous owner joins with their new",
    "name, or when an administrator resolves it.",
  )
  var premiumUsernameOwnedByAnotherAccountError =
    TextComponent(
      "<red>The username '%USERNAME%' still belongs to another account on this server.</red>" +
        "<br><gray>Its previous owner must join once with their new username, " +
        "or an administrator must resolve the conflict."
    )

  @Comment("Shown when a new player's username cannot be used on this server.")
  var usernameUnavailableKickMessage =
    TextComponent(
      "<red>The username '%USERNAME%' cannot be used on this server.</red>" +
        "<br><gray>Please choose another username."
    )

  @Comment("Usually caused by API rate limit.")
  var profileApiFailureKickMessage =
    TextComponent(
      "<red>We couldn't verify your profile with Mojang APIs. Please try again later.</red>"
    )

  @Comment(
    "Shown when a login is refused because of an internal error (the cause is in the proxy log),",
    "or because a premium login reached the proxy without Mojang authentication.",
  )
  var unexpectedLoginErrorKickMessage =
    TextComponent("<red>We couldn't verify your login because of an internal error.</red>")

  var loginTimeExceededError =
    TextComponent("<red>You've exceeded login time, please try again</red>")

  var registerTimeExceededError =
    TextComponent("<red>You've exceeded register time, please try again</red>")

  var preAuthHoldTimeoutError =
    TextComponent(
      "<red>NavAuth: The pre-auth hold by another plugin took too long, please try again.</red>"
    )

  @Comment("Shown when another plugin's check before login failed with an error.")
  var preAuthHoldFailedError =
    TextComponent(
      "<red>NavAuth: The pre-auth hold by another plugin failed, please try again later</red>"
    )

  @Comment(
    "Shown when a player who is not logged in can't reach the limbo server and Velocity tries",
    "another server instead.",
  )
  var limboUnreachableError =
    TextComponent("<red>Can't connect you to the login server, please try again later</red>")

  var loginTooManyAttemptsError =
    TextComponent("<red>Too many login attempts. Please try again later.")

  @Comment(
    "Shown when the player's password or 2FA was changed (by an admin or on another proxy) while",
    "they were logging in.",
  )
  var loginCredentialsChangedError =
    TextComponent(
      "<red>Your account was changed while you were logging in. Please join again.</red>"
    )

  @Comment(
    "Offline encryption (offlineEncryptionConfig in config.yml): a cracked player's game did not set up the",
    "encrypted connection. The game shows this text only if it has not switched to encryption",
    "yet; otherwise it shows a connection error.",
  )
  var offlineEncryptionFailedKickMessage =
    TextComponent("<red>Could not set up an encrypted connection. Please try again.</red>")

  var adminCopyPasswordText =
    "<aqua><bold><click:copy_to_clipboard:%PASSWORD%>CLICK HERE TO COPY</click>"

  var yourAccountDataHasBeenMigrated =
    TextComponent("<green>Your account data has been migrated to '%USERNAME%'.")

  var possibleInvalidSessionReconnectError =
    TextComponent(
      "<red>You've tried to log in to a premium account '%USERNAME%' one or more times. " +
        "<br>This might be an invalid session error, caused by one of the following:" +
        "<br> 1. An outdated session. If you own the account, restart your client." +
        "<br> 2. You don't own the premium account. In that case, use a non-premium username."
    )

  @Comment(
    "Notifications which use multification library.",
    "Here you can use chat messages, action bars, sounds etc. combined.",
    "To learn more about multification please read https://navio1430.github.io/NavAuth/docs/configuration/multification.html",
  )
  var multification = NoticesConfig()

  class NoticesConfig : OkaeriConfig() {

    var unexpectedErrorOccurred: Notice = Notice.chat("<red>An unexpected error occurred.")
    var processAlreadyInProgressError: Notice =
      Notice.chat("<red>Process is already in progress. Please wait...")

    var passwordRequiredError: Notice = Notice.chat("<red>Please provide your current password.")
    var twoFactorAlreadyEnabledError: Notice =
      Notice.chat("<red>Your account has 2FA enabled already!")

    var missingPermissionError: Notice =
      Notice.chat("<red>You don't have permission to execute this command.")
    var invalidUsageError: Notice = Notice.chat("<red>Invalid command usage!")
    @Comment("Invalid usage scheme line (single text component only).")
    var invalidUsageLine: TextComponent = TextComponent("<gray> • %SCHEME%")

    var cantUseThisCommandNowError: Notice = Notice.chat("<red>Can't use this command right now.")
    var commandPasswordNotSetForAccountError: Notice =
      Notice.chat("<red>Can't execute this command right now: your account has no password set.")
    var commandNoPremiumAccountWithUsername: Notice =
      Notice.chat(
        "<red>Can't set this account as premium because there's no premium account with username '%USERNAME%'."
      )
    var accountAlreadyPremiumError: Notice =
      Notice.chat("<red>Account is already set as a premium one.")
    var mojangAccountAlreadyLinkedError: Notice =
      Notice.chat(
        "<red>Can't set this account as premium because this Mojang account is already linked to another account."
      )
    var accountNotNonPremiumError: Notice =
      Notice.chat(
        "<red>Can't execute this command right now: your account is not a non-premium one."
      )

    var alreadyTryingToLoginError: Notice =
      Notice.chat(
        "<red>You're already trying to login, please wait for login result before next retry."
      )

    var registerPasswordInvalidError: Notice =
      Notice.chat(
        "<red>The password is invalid. It must be at least 5 characters long, contain a lowercase letter and a digit, and have no spaces."
      )
    var registerPasswordsMustMatchError: Notice = Notice.chat("<red>Both passwords must match.")

    var loginPasswordOnlyInstruction: Notice =
      Notice.chat("<green>Please login using \"/login <password>\" command.</green>")
    var loginTwoFactorOnlyInstruction: Notice =
      Notice.chat("<green>Please login using \"/2fa <code>\" command.</green>")
    var loginPasswordAndTwoFactorInstruction: Notice =
      Notice.chat("<green>Please login using \"/login <password> <2fa_code>\" command.</green>")
    var loggingInInfo: Notice = Notice.chat("<yellow>Logging in, please wait...</yellow>")

    var registerInstruction: Notice =
      Notice.chat("<green>Please register using /register command.</green>")
    var registeringInfo: Notice = Notice.chat("<yellow>Registering, please wait...</yellow>")

    var loginSuccess: Notice =
      Notice.chat("<green>You have been authenticated successfully.</green>")
    var registerSuccess: Notice = Notice.chat("<green>Successfully registered</green>")
    var premiumAuthSuccess: Notice = Notice.chat("<green>Auto-logged in</green>")

    @Comment(
      "Sent once when a player joins, only while offline encryption (offlineEncryptionConfig in config.yml) is",
      "enabled: to players whose connection is encrypted (every premium player, and cracked",
      "players on Minecraft 1.20.5 or newer) and to the others. Empty ('') sends nothing.",
    )
    var connectionEncryptedInfo: Notice =
      Notice.chat("<green>Your connection to this server is encrypted.</green>")
    var connectionNotEncryptedInfo: Notice =
      Notice.chat(
        "<yellow>Your connection to this server is not encrypted. Use Minecraft 1.20.5 or " +
          "newer to keep your password private.</yellow>"
      )

    var accountMigrationSuccess: Notice = Notice.chat("<green>Account migrated successfully!")
    var newPasswordSetSuccess: Notice = Notice.chat("<green>Success! New password set.")

    var wrongCredentialsError: Notice = Notice.chat("<red>Wrong credentials provided!")

    var twoFactorDisabledSuccess: Notice = Notice.chat("<green>2FA is now disabled!")
    var twoFactorEnabledSuccess: Notice = Notice.chat("<green>2FA is now enabled!")
    var twoFactorCodeRequiredError: Notice =
      Notice.chat("<red>Please provide two-factor authentication code.")
    var twoFactorSessionNotFound: Notice =
      Notice.chat(
        "<red>2FA setup session not found. Please try again using /setup2fa command first."
      )
    var twoFactorWrongCodeError: Notice = Notice.chat("<red>Wrong 2FA code!")
    var twoFactorAlreadyDisabledError: Notice =
      Notice.chat("<red>Your account has 2FA disabled already.")
    var twoFactorDisablePasswordRequiredError: Notice =
      Notice.chat(
        "<red>Your account has no password, so 2FA cannot be disabled. Ask an administrator to set a password first."
      )

    @Comment(
      "Sent by /setup2fa and /generate2faqr when the QR map appears in the player's hand (chat",
      "and title). The secret is never sent in chat (Minecraft writes chat to the player's log",
      "files): its QR code is only on the map.",
    )
    var twoFactorSetupScanMap: Notice =
      Notice.builder()
        .chat(
          """
          <#00ff88><bold>🔐 2FA setup started</bold>
          <gray>1. Look at the map in your hand and scan its QR code with an authenticator app
          <gray>   (Google Authenticator, Authy, Microsoft Authenticator, Aegis, ...).
          <gray>2. Type the 6-digit code from the app: <white>/verify2fa <code>
          <red><bold>⚠ Never show the map to anyone, not even admins!</bold>
          <gray><i>⏱ Time left: %REMAINING_SECONDS%s</i>
          """
            .trimIndent()
        )
        .title(
          "<red><bold>⚠ Don't show this to anyone!",
          "<gray>Scan the map with your authenticator app",
        )
        .build()

    @Comment("/setup2fa when the PacketEvents plugin is not installed on the proxy.")
    var twoFactorSetupUnavailable: Notice =
      Notice.chat(
        "<red>The 2FA setup is not available on this server yet. Please contact an administrator."
      )

    @Comment(
      "The QR map left the player's hand (dropped, moved, another hotbar slot, server switch);",
      "their own item is back.",
    )
    var twoFactorQrMapRemoved: Notice =
      Notice.chat("<gray>The 2FA QR map is gone. Type <white>/setup2fa</white> to get it back.")

    var adminCmdUsernameIsInvalid: Notice =
      Notice.chat("<red>Provided username '%USERNAME%' is invalid.")
    var adminCmdAccountIsPremiumError: Notice =
      Notice.chat("<red>Can't execute the command! Account '%USERNAME%' is set to premium mode.")
    var adminCmdAccountIsAlreadyNonPremiumError: Notice =
      Notice.chat("<red>Account '%USERNAME%' is already a non-premium account.")
    var adminCmdUseForceCrackedFirst: Notice = Notice.chat("<red>Use /forcecracked command first.")
    var adminCmdCantMigrateToExistingPremiumAccount: Notice =
      Notice.chat(
        "<red>Provided username '%USERNAME%' is found as Mojang premium profile. Can't migrate to premium account."
      )
    var adminCmdUsernameAlreadyTakenError: Notice =
      Notice.chat(
        "<red>Username '%USERNAME%' is already taken. Please try again with a different username."
      )
    var adminCmdUsernameNotPremiumError: Notice =
      Notice.chat(
        "<red>Can't find '%USERNAME%' user in Mojang database. This player can't be migrated to premium mode."
      )
    var adminCmdMojangAccountAlreadyLinkedError: Notice =
      Notice.chat(
        "<red>The Mojang account for '%USERNAME%' is already linked to another NavAuth account. This player can't be migrated to premium mode."
      )

    var adminCmdPasswordSetUpdating: Notice =
      Notice.chat("<yellow>Updating password, please wait...")
    var adminCmdPasswordSetSuccess: Notice =
      Notice.chat("<green>Success! User '%USERNAME%' password was set.")
    var adminCmdAccountMigratedToNonPremiumSuccess: Notice =
      Notice.chat(
        "<green>User '%USERNAME%' has been successfully migrated to non-premium mode. Their new password is: %PASSWORD_TEXT%"
      )
    var adminCmdUserDataMigratedSuccess: Notice =
      Notice.chat(
        "<green>Success! User '%OLD_USERNAME%' data has been migrated to '%NEW_USERNAME%'."
      )
    var adminCmdUserPremiumMigrationSuccess: Notice =
      Notice.chat("<green>User '%USERNAME%' successfully migrated to premium mode.")

    var adminCmdReloadingConfig: Notice = Notice.chat("<green>Reloading configuration...")
    var adminCmdConfigReloadSuccess: Notice = Notice.chat("<green>Config %NAME% has been reloaded.")
    var adminCmdConfigReloadError: Notice =
      Notice.chat("<red>Failed to reload %NAME% configuration! Error: %CAUSE%")

    var adminCmdCacheCleared: Notice =
      Notice.chat(
        "<green>Cleared the cached premium answers and accounts (with Redis, on every proxy)."
      )
    var adminCmdCacheClearedName: Notice =
      Notice.chat(
        "<green>Cleared the cached premium answer and account of '%USERNAME%' (with Redis, on every proxy)."
      )
  }
}
