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

package pl.spcode.navauth.common.application.credentials

import com.google.inject.Inject
import com.google.inject.Singleton
import com.google.inject.name.Named
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletableFuture.completedFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.application.credentials.queue.EncryptionQueueService
import pl.spcode.navauth.common.domain.common.TransactionService
import pl.spcode.navauth.common.domain.credentials.CredentialsSummary
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.credentials.TOTPSecret
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.credentials.UserCredentialsRepository
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.TOTP2FA

@Singleton
class UserCredentialsService
@Inject
constructor(
  val credentialsRepository: UserCredentialsRepository,
  val transactionService: TransactionService,
  val credentialsHasherFactory: CredentialsHasherFactory,
  val encryptionQueueService: EncryptionQueueService,
  @param:Named("db") val dbExecutor: ThreadPoolExecutor,
) {

  private val logger: Logger = LoggerFactory.getLogger(javaClass)

  /** The last TOTP time step accepted per account (see [verifyCode]). */
  private val usedTotpSteps = UsedTotpSteps()

  /** Accounts whose password rehash is queued or running (see [rehashAfterLogin]). */
  private val pendingRehashes: MutableSet<UserUuid> = ConcurrentHashMap.newKeySet()

  fun findCredentials(user: User): UserCredentials? {
    return credentialsRepository.findByUser(user)
  }

  /**
   * Whether the database still holds exactly [credentials] for their account: false once the
   * password or 2FA secret was changed or removed, or the account removed, after they were read (an
   * admin command, another proxy). Reads the database on the `db` executor.
   */
  fun isStillStored(credentials: UserCredentials): CompletableFuture<Boolean> =
    CompletableFuture.supplyAsync(
      {
        transactionService.inTransaction {
          credentialsRepository.findByUserUuid(credentials.userUuid)
        } == credentials
      },
      dbExecutor,
    )

  /**
   * Whether [user] has a password and 2FA; may answer from the proxy's read cache: only for showing
   * them (`/lookup`), never for checking a password or 2FA code.
   */
  fun findCredentialsSummaryCached(user: User): CredentialsSummary? {
    return credentialsRepository.findSummaryByUserCached(user)
  }

  /**
   * Stores the user credentials after validation.
   *
   * @param user the user to whom the provided credentials belong
   * @param userCredentials the credentials to be stored for the user
   * @throws IllegalArgumentException if the provided credentials do not match the user or if the
   *   user does not require credentials
   */
  fun storeUserCredentials(user: User, userCredentials: UserCredentials) {
    require(userCredentials.userUuid == user.uuid) {
      "provided credentials do not belong to the provided user"
    }
    require(user.credentialsRequired) {
      "cannot store credentials for a user without credentials required property"
    }

    credentialsRepository.save(userCredentials)
  }

  /**
   * Stores the first credentials of a user that was just inserted in the same transaction. A
   * credentials row already under that uuid belongs to no account (the user insert would have
   * failed otherwise), e.g. after a user row was deleted by hand, so it is replaced.
   *
   * @throws IllegalArgumentException if the provided credentials do not match the user or if the
   *   user does not require credentials
   */
  fun storeNewUserCredentials(user: User, userCredentials: UserCredentials) {
    require(userCredentials.userUuid == user.uuid) {
      "provided credentials do not belong to the provided user"
    }
    require(user.credentialsRequired) {
      "cannot store credentials for a user without credentials required property"
    }

    credentialsRepository.deleteByUser(user)
    credentialsRepository.insert(userCredentials)
  }

  /**
   * Deletes the credentials associated with the given user.
   *
   * @param user the user whose credentials are to be deleted
   * @throws IllegalArgumentException if the user has the `credentialsRequired` property set to true
   */
  fun deleteUserCredentials(user: User) {
    require(!user.credentialsRequired) {
      "cannot delete credentials for a user with credentials required property"
    }
    credentialsRepository.deleteByUser(user)
  }

  // TODO: add full link qualifier for exception (requires new formatting plugin)
  /**
   * @param password the raw (not hashed) password
   * @throws
   *   pl.spcode.navauth.common.application.credentials.queue.EncryptionTaskAlreadyQueuedException
   *   if task is already queued
   */
  fun enqueueVerifyPassword(
    credentials: UserCredentials,
    password: String,
    playerId: UUID,
  ): CompletableFuture<Boolean> {
    require(credentials.hashedPassword != null) { "credentials must have password hash" }

    val passwordHash = credentials.hashedPassword.passwordHash
    val hasher = credentialsHasherFactory.createHasher(credentials.hashedPassword.algo)

    val future = CompletableFuture<Boolean>()
    encryptionQueueService.submitTask(
      playerId = playerId,
      operation = { finishTask ->
        try {
          val result = hasher.verify(password, passwordHash)
          finishTask()
          future.complete(result)
        } catch (ex: Exception) {
          logger.error(
            "Unexpected error occurred while trying to verify user id='${playerId}' password",
            ex,
          )
          future.completeExceptionally(ex)
        }
      },
      onCancelled = {
        future.completeExceptionally(
          CancellationException("Password verification task was cancelled")
        )
      },
    )
    return future
  }

  // TODO: add full link qualifier for exception (requires new formatting plugin)
  /**
   * @param password the raw (not hashed) password
   * @param playerId the id of the player for queue tracking
   * @return the hash; a failed future (and nothing queued) when the configured hashing algorithm
   *   cannot hash new passwords
   * @throws EncryptionTaskAlreadyQueuedException if task is already queued
   */
  fun enqueueHashPassword(password: String, playerId: UUID): CompletableFuture<HashedPassword> {
    val hasher =
      try {
        credentialsHasherFactory.createDefaultHasher()
      } catch (ex: IllegalArgumentException) {
        logger.error("Cannot hash a new password: {}", ex.message)
        return CompletableFuture.failedFuture(ex)
      }
    val future = CompletableFuture<HashedPassword>()
    encryptionQueueService.submitTask(
      playerId = playerId,
      operation = { finishTask ->
        try {
          val result = hasher.hash(password)
          finishTask()
          future.complete(result)
        } catch (ex: Exception) {
          logger.error(
            "Unexpected error occurred while trying to hash password for player id='${playerId}'",
            ex,
          )
          future.completeExceptionally(ex)
        }
      },
      onCancelled = {
        future.completeExceptionally(CancellationException("Password hash task was cancelled"))
      },
    )
    return future
  }

  /**
   * Called after a successful login with [password], which matched the stored hash in
   * [credentials]. When `passwordsConfig.rehashOnLogin` (`config.yml`) is on and that hash does not
   * use the configured algorithm and settings ([CredentialsHasherFactory.needsRehash]), hashes the
   * password again as a low-priority task of the encryption queue (behind every login, skipped
   * while the queue is saturated), then stores it on the `db` executor only while the stored hash
   * is still the one in [credentials]: a password change at the same time wins. At most one rehash
   * per account is queued or running.
   *
   * Never throws and never waits; the future tells what happened.
   */
  fun rehashAfterLogin(
    credentials: UserCredentials,
    password: String,
  ): CompletableFuture<PasswordRehashResult> {
    val verified =
      credentials.hashedPassword ?: return completedFuture(PasswordRehashResult.NOT_NEEDED)
    val account = credentials.userUuid
    try {
      if (!credentialsHasherFactory.passwordsConfig.rehashOnLogin) {
        return completedFuture(PasswordRehashResult.DISABLED)
      }
      if (!credentialsHasherFactory.needsRehash(verified)) {
        return completedFuture(PasswordRehashResult.NOT_NEEDED)
      }
      if (!credentialsHasherFactory.createDefaultHasher().canHash(password)) {
        return completedFuture(PasswordRehashResult.UNSUPPORTED_PASSWORD)
      }
      if (!pendingRehashes.add(account)) {
        return completedFuture(PasswordRehashResult.ALREADY_QUEUED)
      }
    } catch (ex: RuntimeException) {
      logRehashFailure(account, ex)
      return completedFuture(PasswordRehashResult.FAILED)
    }

    val result =
      try {
        enqueueRehash(account, verified, password)
      } catch (ex: RuntimeException) {
        logRehashFailure(account, ex)
        completedFuture(PasswordRehashResult.FAILED)
      }
    return result.whenComplete { _, _ -> pendingRehashes.remove(account) }
  }

  private fun enqueueRehash(
    account: UserUuid,
    verified: HashedPassword,
    password: String,
  ): CompletableFuture<PasswordRehashResult> {
    val hasher = credentialsHasherFactory.createDefaultHasher()
    val hashed = CompletableFuture<HashedPassword>()
    val queued = encryptionQueueService.submitLowPriorityTask {
      try {
        hashed.complete(hasher.hash(password))
      } catch (ex: Throwable) {
        hashed.completeExceptionally(ex)
      }
    }
    if (!queued) {
      logger.debug("Password rehash of user id='{}' skipped: the encryption queue is busy", account)
      return completedFuture(PasswordRehashResult.QUEUE_SATURATED)
    }

    return hashed
      .thenApplyAsync(
        { newPassword ->
          if (credentialsRepository.replacePasswordIfUnchanged(account, verified, newPassword)) {
            logger.debug(
              "Password of user id='{}' rehashed from {} to {}",
              account,
              verified.algo,
              newPassword.algo,
            )
            PasswordRehashResult.REHASHED
          } else {
            PasswordRehashResult.PASSWORD_CHANGED
          }
        },
        dbExecutor,
      )
      .exceptionally { ex ->
        logRehashFailure(account, (ex as? CompletionException)?.cause ?: ex)
        PasswordRehashResult.FAILED
      }
  }

  private fun logRehashFailure(account: UserUuid, ex: Throwable) {
    // the exception's class only: database exceptions quote the statement with its values (hashes)
    logger.warn(
      "Could not rehash the password of user id='{}' ({}); the old hash stays and is tried again " +
        "at the next login",
      account,
      ex.javaClass.name,
    )
  }

  /**
   * Logs how many stored passwords use each hashing algorithm ([describePasswordAlgorithms]). Runs
   * on the `db` executor, so startup does not wait for the count.
   */
  fun logPasswordAlgorithmCounts(): CompletableFuture<Void> =
    CompletableFuture.runAsync(
        {
          val counts = credentialsRepository.countPasswordsByAlgorithm()
          logger.info(describePasswordAlgorithms(counts))
        },
        dbExecutor,
      )
      .exceptionally { ex ->
        logger.warn(
          "Could not count the stored passwords per hashing algorithm ({})",
          ((ex as? CompletionException)?.cause ?: ex).javaClass.name,
        )
        null
      }

  /**
   * One line: the number of stored passwords per algorithm, with `hashingAlgorithm` and
   * `rehashOnLogin`.
   */
  fun describePasswordAlgorithms(counts: Map<HashingAlgorithm, Long>): String {
    val config = credentialsHasherFactory.passwordsConfig
    val perAlgorithm =
      HashingAlgorithm.entries
        .filter { (counts[it] ?: 0) > 0 }
        .joinToString(", ") { "$it ${counts[it]}" }
        .ifEmpty { "none" }
    return "Stored passwords per hashing algorithm: $perAlgorithm (hashingAlgorithm: " +
      "${config.hashingAlgorithm}, rehashOnLogin: ${config.rehashOnLogin})"
  }

  /**
   * The time step of [code] when it is a valid 2FA code that this account has not used yet, else
   * null. Does not use the code up: call [useCodeStep] once the whole login succeeded.
   */
  fun findUnusedCodeStep(credentials: UserCredentials, code: String): Long? {
    require(credentials.totpSecret != null) { "credentials do not have a TOTP secret" }
    val step = TOTP2FA().findMatchingStep(credentials.totpSecret, code) ?: return null
    val lastStep = usedTotpSteps.lastStep(credentials.userUuid)
    return if (lastStep == null || step > lastStep) step else null
  }

  /**
   * Marks the code of [step] as used for this account. False when that step or a later one was used
   * in the meantime; the code must then be refused.
   */
  fun useCodeStep(credentials: UserCredentials, step: Long): Boolean {
    return usedTotpSteps.use(credentials.userUuid, step)
  }

  /** Checks a 2FA code and uses it up: each code is accepted once per account. */
  fun verifyCode(credentials: UserCredentials, code: String): Boolean {
    val step = findUnusedCodeStep(credentials, code) ?: return false
    return useCodeStep(credentials, step)
  }

  /**
   * Checks a code of a 2FA secret that is not stored yet (the setup secret of `/verify2fa`) and
   * uses it up for [account] like a login code, so the code that confirmed the setup is not
   * accepted again.
   */
  fun verifySetupCode(account: UserUuid, secret: TOTPSecret, code: String): Boolean {
    val step = TOTP2FA().findMatchingStep(secret, code) ?: return false
    return usedTotpSteps.use(account, step)
  }

  /**
   * Updates the password for a given user to a new hashed password, keeping a 2FA secret. A
   * non-premium user without a credentials row (left without one by an older release) gets a new
   * row with the password; a premium user must already have credentials.
   *
   * @param user the user whose password needs to be updated
   * @param newPassword the new raw password to be hashed and stored
   * @throws EncryptionTaskAlreadyQueuedException if task is already queued
   */
  fun updatePassword(user: User, newPassword: String): CompletableFuture<Unit> {
    return enqueueHashPassword(newPassword, user.uuid.value)
      .thenApplyAsync(
        { hashedPassword ->
          transactionService.inTransaction {
            val credentials = findCredentials(user)
            val newCredentials =
              when {
                credentials != null -> credentials.withNewPassword(hashedPassword)
                !user.isPremium -> UserCredentials.create(user, hashedPassword, null)
                else -> throw IllegalArgumentException("user does not have credentials")
              }
            storeUserCredentials(user, newCredentials)
          }
        },
        dbExecutor,
      )
  }
}
