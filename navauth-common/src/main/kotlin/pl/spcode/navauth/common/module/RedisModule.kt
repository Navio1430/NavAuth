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

package pl.spcode.navauth.common.module

import com.google.inject.AbstractModule
import com.google.inject.Provides
import com.google.inject.Singleton
import pl.spcode.navauth.common.config.RedisConfig
import pl.spcode.navauth.common.infra.cache.CacheInvalidationBus
import pl.spcode.navauth.common.infra.mojang.SharedProfileTier
import pl.spcode.navauth.common.infra.redis.DisabledRedis
import pl.spcode.navauth.common.infra.redis.LettuceRedis
import pl.spcode.navauth.common.infra.redis.RedisProfileTier
import pl.spcode.navauth.common.infra.redis.SharedRedis

/**
 * The optional Redis connection (`redisConfig` of `config.yml`) and what uses it. Not connected
 * yet: the plugin calls [SharedRedis.start] once the database is ready.
 */
class RedisModule : AbstractModule() {

  override fun configure() {
    bind(CacheInvalidationBus::class.java).`in`(Singleton::class.java)
  }

  @Provides
  @Singleton
  fun provideSharedRedis(config: RedisConfig): SharedRedis =
    if (config.enabled) LettuceRedis(config) else DisabledRedis

  @Provides
  @Singleton
  fun provideSharedProfileTier(redis: SharedRedis, bus: CacheInvalidationBus): SharedProfileTier =
    if (redis.enabled) RedisProfileTier(redis, bus) else SharedProfileTier.NONE
}
