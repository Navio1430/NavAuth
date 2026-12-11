/*
 * NavAuth
 * Copyright © 2026 Oliwier Fijas (Navio1430)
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

package unit.mojang

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import java.time.Duration
import java.util.UUID
import pl.spcode.navauth.common.application.mojang.ProfileApiFetchException
import pl.spcode.navauth.common.application.mojang.ProfileLookup
import pl.spcode.navauth.common.config.MojangAPIConfig
import pl.spcode.navauth.common.domain.mojang.MojangProfile
import pl.spcode.navauth.common.domain.mojang.MojangProfileApi
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.mojang.CachedProfile
import pl.spcode.navauth.common.infra.mojang.CompositeProfileService
import pl.spcode.navauth.common.infra.mojang.MineToolsProfileService
import pl.spcode.navauth.common.infra.mojang.MojangProfileServiceImpl
import pl.spcode.navauth.common.infra.mojang.PlayerDbProfileService
import pl.spcode.navauth.common.infra.mojang.ProfileApiCooldowns
import pl.spcode.navauth.common.infra.mojang.ProfileApiNoAnswerException
import pl.spcode.navauth.common.infra.mojang.ProfileApiRateLimitedException
import pl.spcode.navauth.common.infra.mojang.ProfileCache
import pl.spcode.navauth.common.infra.mojang.ProfileSource

class CompositeProfileServiceTest :
  FunSpec({
    lateinit var config: MojangAPIConfig
    lateinit var mineTools: MineToolsProfileService
    lateinit var mojang: MojangProfileServiceImpl
    lateinit var playerDb: PlayerDbProfileService
    lateinit var clock: TestClock
    lateinit var cache: ProfileCache
    lateinit var service: CompositeProfileService

    val username = Username("test")
    val minetoolsProfile = MojangProfile(MojangId(UUID.randomUUID()), Username("MinetoolsPlayer"))
    val mojangProfile = MojangProfile(MojangId(UUID.randomUUID()), Username("MojangPlayer"))

    beforeTest {
      config = MojangAPIConfig()
      // most cases below were written for this order; the default order has its own cases
      config.apiOrder = listOf(MojangProfileApi.MINETOOLS, MojangProfileApi.MOJANG)
      mineTools = mockk()
      mojang = mockk()
      playerDb = mockk()
      clock = TestClock()
      cache = mockk()
      every { cache.putFound(any(), any(), any()) } just runs
      every { cache.putNotFound(any()) } just runs
      service =
        CompositeProfileService(
          config,
          mojang,
          mineTools,
          playerDb,
          cache,
          ProfileApiCooldowns(config, clock),
        )
    }

    test("returns cached profile without calling APIs") {
      every { cache.get(username, any()) } returns
        CachedProfile.Found(minetoolsProfile, ProfileSource.MINETOOLS)

      val result = service.fetchProfileInfo(username)

      result shouldBe minetoolsProfile
    }

    test("queries the first API of the order and returns its result") {
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } returns minetoolsProfile

      val result = service.fetchProfileInfo(username)

      result shouldBe minetoolsProfile
    }

    test("falls back to mojang when minetools returns null") {
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } returns null
      every { mojang.fetchProfileInfo(username) } returns mojangProfile

      val result = service.fetchProfileInfo(username)

      result shouldBe mojangProfile
    }

    test("falls back to mojang when minetools throws") {
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } throws RuntimeException("minetools error")
      every { mojang.fetchProfileInfo(username) } returns mojangProfile

      val result = service.fetchProfileInfo(username)

      result shouldBe mojangProfile
    }

    test("returns null when all APIs return null") {
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } returns null
      every { mojang.fetchProfileInfo(username) } returns null

      val result = service.fetchProfileInfo(username)

      result.shouldBeNull()
    }

    test("throws when all APIs throw") {
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } throws RuntimeException("minetools error")
      every { mojang.fetchProfileInfo(username) } throws RuntimeException("mojang error")

      val exception = shouldThrow<ProfileApiFetchException> { service.fetchProfileInfo(username) }

      exception.causes
        .map { it.message }
        .shouldContainExactlyInAnyOrder("minetools error", "mojang error")
      exception.outcome shouldBe "MINETOOLS: failed, MOJANG: failed"
    }

    test("throws when minetools returns null and mojang throws") {
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } returns null
      every { mojang.fetchProfileInfo(username) } throws RuntimeException("mojang timeout")

      val exception = shouldThrow<ProfileApiFetchException> { service.fetchProfileInfo(username) }

      exception.causes.map { it.message }.shouldContainExactlyInAnyOrder("mojang timeout")
      // MineTools answered; only Mojang failed
      exception.outcome shouldBe "MINETOOLS: not found, MOJANG: failed"
      exception.message shouldBe "Profile lookup of ${username.value} failed (${exception.outcome})"
    }

    test("returns null when minetools throws and mojang answers not found") {
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } throws RuntimeException("minetools error")
      every { mojang.fetchProfileInfo(username) } returns null

      val result = service.fetchProfileInfo(username)

      result.shouldBeNull()
    }

    test("caches NotFound when minetools throws and mojang answers not found") {
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } throws RuntimeException("minetools error")
      every { mojang.fetchProfileInfo(username) } returns null

      service.fetchProfileInfo(username, useNotFoundCache = true).shouldBeNull()

      verify(exactly = 1) { cache.putNotFound(username) }
    }

    test("throws when mojang throws and minetools answers not found") {
      config.apiOrder = listOf(MojangProfileApi.MOJANG, MojangProfileApi.MINETOOLS)
      every { cache.get(username, any()) } returns null
      every { mojang.fetchProfileInfo(username) } throws RuntimeException("mojang error")
      every { mineTools.fetchProfileInfo(username) } returns null

      val exception = shouldThrow<ProfileApiFetchException> { service.fetchProfileInfo(username) }

      exception.causes.map { it.message }.shouldContainExactlyInAnyOrder("mojang error")
    }

    test("throws when minetools is the only API and throws") {
      config.apiOrder = listOf(MojangProfileApi.MINETOOLS)
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } throws RuntimeException("minetools error")

      shouldThrow<ProfileApiFetchException> { service.fetchProfileInfo(username) }
    }

    test("lookupProfile passes on whether a cached answer may rename an account") {
      val shared = CachedProfile.Found(minetoolsProfile, ProfileSource.MINETOOLS, shared = true)
      every { cache.get(username, true) } returns shared

      service.lookupProfile(username) shouldBe ProfileLookup(minetoolsProfile, false)
    }

    test("fetchProfileInfo skips shared answers and asks the APIs") {
      every { cache.get(username, false) } returns null
      every { mineTools.fetchProfileInfo(username) } returns minetoolsProfile

      service.fetchProfileInfo(username) shouldBe minetoolsProfile
      verify(exactly = 1) { cache.get(username, false) }
      verify(exactly = 1) { cache.putFound(username, minetoolsProfile, ProfileSource.MINETOOLS) }
    }

    test("an API answer may rename an account") {
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } returns minetoolsProfile

      service.lookupProfile(username) shouldBe ProfileLookup(minetoolsProfile, true)
    }

    test("forget and rememberVerified reach the cache") {
      every { cache.invalidate(username) } just runs
      every { cache.putVerified(mojangProfile) } just runs

      service.forget(username)
      service.rememberVerified(mojangProfile)

      verify(exactly = 1) { cache.invalidate(username) }
      verify(exactly = 1) { cache.putVerified(mojangProfile) }
    }

    test("returns minetools result and caches it") {
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } returns minetoolsProfile
      every { cache.putFound(username, minetoolsProfile, ProfileSource.MINETOOLS) } returns Unit

      val result = service.fetchProfileInfo(username)

      result shouldBe minetoolsProfile
    }

    test("falls back when minetools throws, returns mojang result and caches it") {
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } throws RuntimeException("minetools error")
      every { mojang.fetchProfileInfo(username) } returns mojangProfile
      every { cache.putFound(username, mojangProfile, ProfileSource.MOJANG) } returns Unit

      val result = service.fetchProfileInfo(username)

      result shouldBe mojangProfile
    }

    test("uses configured order: MOJANG first then MINETOOLS") {
      config.apiOrder = listOf(MojangProfileApi.MOJANG, MojangProfileApi.MINETOOLS)
      every { cache.get(username, any()) } returns null
      every { mojang.fetchProfileInfo(username) } returns mojangProfile

      val result = service.fetchProfileInfo(username)

      result shouldBe mojangProfile
    }

    test("returns first result from configured order with single API") {
      config.apiOrder = listOf(MojangProfileApi.MOJANG)
      every { cache.get(username, any()) } returns null
      every { mojang.fetchProfileInfo(username) } returns mojangProfile

      val result = service.fetchProfileInfo(username)

      result shouldBe mojangProfile
    }

    test("returns null from cached NotFound without calling APIs when useNotFoundCache") {
      every { cache.get(username, any()) } returns CachedProfile.NotFound

      val result = service.fetchProfileInfo(username, useNotFoundCache = true)

      result.shouldBeNull()
    }

    test("ignores cached NotFound and calls APIs when useNotFoundCache is false") {
      every { cache.get(username, any()) } returns CachedProfile.NotFound
      every { mineTools.fetchProfileInfo(username) } returns minetoolsProfile

      val result = service.fetchProfileInfo(username)

      result shouldBe minetoolsProfile
    }

    test("caches NotFound when all APIs return null and useNotFoundCache is true") {
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } returns null
      every { mojang.fetchProfileInfo(username) } returns null
      every { cache.putNotFound(username) } returns Unit

      val result = service.fetchProfileInfo(username, useNotFoundCache = true)

      result.shouldBeNull()
    }

    test("does not cache NotFound when useNotFoundCache is false") {
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } returns null
      every { mojang.fetchProfileInfo(username) } returns null

      val result = service.fetchProfileInfo(username)

      result.shouldBeNull()
    }

    test("does not cache NotFound when APIs throw") {
      every { cache.get(username, any()) } returns null
      every { mineTools.fetchProfileInfo(username) } throws RuntimeException("minetools error")
      every { mojang.fetchProfileInfo(username) } throws RuntimeException("mojang error")

      shouldThrow<ProfileApiFetchException> {
        service.fetchProfileInfo(username, useNotFoundCache = true)
      }
    }

    val playerDbProfile = MojangProfile(MojangId(UUID.randomUUID()), Username("PlayerDbPlayer"))

    fun useDefaultOrder() {
      config.apiOrder = MojangAPIConfig().apiOrder
      every { cache.get(username, any()) } returns null
    }

    test("the default order is PLAYERDB, MINETOOLS, MOJANG") {
      MojangAPIConfig().apiOrder shouldBe
        listOf(MojangProfileApi.PLAYERDB, MojangProfileApi.MINETOOLS, MojangProfileApi.MOJANG)
    }

    test("asks PlayerDB first by default and returns its result") {
      useDefaultOrder()
      every { playerDb.fetchProfileInfo(username) } returns playerDbProfile

      service.fetchProfileInfo(username) shouldBe playerDbProfile

      verify(exactly = 0) { mineTools.fetchProfileInfo(any()) }
      verify(exactly = 0) { mojang.fetchProfileInfo(any()) }
    }

    test("a not-found name asks every API of the default order") {
      useDefaultOrder()
      every { playerDb.fetchProfileInfo(username) } returns null
      every { mineTools.fetchProfileInfo(username) } returns null
      every { mojang.fetchProfileInfo(username) } returns null

      service.fetchProfileInfo(username).shouldBeNull()

      verify(exactly = 1) { playerDb.fetchProfileInfo(username) }
      verify(exactly = 1) { mineTools.fetchProfileInfo(username) }
      verify(exactly = 1) { mojang.fetchProfileInfo(username) }
    }

    test("a rate-limited API is skipped until its Retry-After has passed") {
      useDefaultOrder()
      every { playerDb.fetchProfileInfo(username) } throws
        ProfileApiRateLimitedException(MojangProfileApi.PLAYERDB, "30")
      every { mineTools.fetchProfileInfo(username) } returns minetoolsProfile

      service.fetchProfileInfo(username) shouldBe minetoolsProfile

      clearMocks(playerDb)
      clock.advance(Duration.ofSeconds(29))
      service.fetchProfileInfo(username) shouldBe minetoolsProfile
      verify(exactly = 0) { playerDb.fetchProfileInfo(any()) }

      clock.advance(Duration.ofSeconds(1))
      every { playerDb.fetchProfileInfo(username) } returns playerDbProfile
      service.fetchProfileInfo(username) shouldBe playerDbProfile
    }

    test("Mojang's 429 without Retry-After skips it for rateLimitCooldown") {
      config.apiOrder = listOf(MojangProfileApi.MOJANG, MojangProfileApi.MINETOOLS)
      config.rateLimitCooldown = Duration.ofSeconds(60)
      every { cache.get(username, any()) } returns null
      every { mojang.fetchProfileInfo(username) } throws
        ProfileApiRateLimitedException(MojangProfileApi.MOJANG, null)
      every { mineTools.fetchProfileInfo(username) } returns minetoolsProfile

      service.fetchProfileInfo(username) shouldBe minetoolsProfile
      clock.advance(Duration.ofSeconds(59))
      service.fetchProfileInfo(username) shouldBe minetoolsProfile
      verify(exactly = 1) { mojang.fetchProfileInfo(username) }

      clock.advance(Duration.ofSeconds(1))
      every { mojang.fetchProfileInfo(username) } returns mojangProfile
      service.fetchProfileInfo(username) shouldBe mojangProfile
    }

    test("fails without asking anything when every API is rate limited") {
      useDefaultOrder()
      every { playerDb.fetchProfileInfo(username) } throws
        ProfileApiRateLimitedException(MojangProfileApi.PLAYERDB, "60")
      every { mineTools.fetchProfileInfo(username) } throws
        ProfileApiRateLimitedException(MojangProfileApi.MINETOOLS, "60")
      every { mojang.fetchProfileInfo(username) } throws
        ProfileApiRateLimitedException(MojangProfileApi.MOJANG, "60")
      shouldThrow<ProfileApiFetchException> { service.fetchProfileInfo(username) }.outcome shouldBe
        "PLAYERDB: rate limited, MINETOOLS: rate limited, MOJANG: rate limited"

      clock.advance(Duration.ofSeconds(10))
      val exception = shouldThrow<ProfileApiFetchException> { service.fetchProfileInfo(username) }

      exception.outcome shouldBe
        "PLAYERDB: rate limited, not asked for 50 s, MINETOOLS: rate limited, not asked for 50 s, " +
          "MOJANG: rate limited, not asked for 50 s"
      verify(exactly = 1) { playerDb.fetchProfileInfo(username) }
      verify(exactly = 1) { mojang.fetchProfileInfo(username) }
    }

    test("a skipped rate-limited Mojang cannot turn the others' not found into not found") {
      useDefaultOrder()
      every { playerDb.fetchProfileInfo(username) } returns null
      every { mineTools.fetchProfileInfo(username) } returns null
      every { mojang.fetchProfileInfo(username) } throws
        ProfileApiRateLimitedException(MojangProfileApi.MOJANG, null)

      shouldThrow<ProfileApiFetchException> { service.fetchProfileInfo(username) }
      shouldThrow<ProfileApiFetchException> { service.fetchProfileInfo(username) }
    }

    test("no answer from PlayerDB keeps it first and Mojang's not found decides") {
      useDefaultOrder()
      every { playerDb.fetchProfileInfo(username) } throws
        ProfileApiNoAnswerException(MojangProfileApi.PLAYERDB, "upstream failure")
      every { mineTools.fetchProfileInfo(username) } returns null
      every { mojang.fetchProfileInfo(username) } returns null

      service.fetchProfileInfo(username).shouldBeNull()

      clearMocks(playerDb, mineTools, mojang)
      every { playerDb.fetchProfileInfo(username) } returns playerDbProfile
      service.fetchProfileInfo(username) shouldBe playerDbProfile
      verify(exactly = 0) { mineTools.fetchProfileInfo(any()) }
    }

    test("no answer from PlayerDB is not not found when Mojang cannot decide") {
      useDefaultOrder()
      every { playerDb.fetchProfileInfo(username) } throws
        ProfileApiNoAnswerException(MojangProfileApi.PLAYERDB, "upstream failure")
      every { mineTools.fetchProfileInfo(username) } returns null
      every { mojang.fetchProfileInfo(username) } throws RuntimeException("mojang down")

      shouldThrow<ProfileApiFetchException> { service.fetchProfileInfo(username) }.outcome shouldBe
        "PLAYERDB: no answer, MINETOOLS: not found, MOJANG: failed"
    }

    test("a failed API is asked last during failureCooldown, then in its place again") {
      useDefaultOrder()
      config.failureCooldown = Duration.ofSeconds(30)
      every { playerDb.fetchProfileInfo(username) } throws RuntimeException("timeout")
      every { mineTools.fetchProfileInfo(username) } returns null
      every { mojang.fetchProfileInfo(username) } returns null
      service.fetchProfileInfo(username).shouldBeNull()

      val exception =
        shouldThrow<ProfileApiFetchException> {
          every { mojang.fetchProfileInfo(username) } throws RuntimeException("mojang down")
          service.fetchProfileInfo(username)
        }
      // PlayerDB moved behind Mojang
      exception.outcome shouldBe "MINETOOLS: not found, MOJANG: failed, PLAYERDB: failed"

      clock.advance(Duration.ofSeconds(30))
      every { playerDb.fetchProfileInfo(username) } returns playerDbProfile
      service.fetchProfileInfo(username) shouldBe playerDbProfile
    }
  })
