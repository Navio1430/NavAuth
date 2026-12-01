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
import com.google.inject.name.Named
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import pl.spcode.navauth.common.infra.concurrent.NamedThreadFactory

class ExecutorsModule : AbstractModule() {

  @Provides
  @Singleton
  @Named("db")
  fun provideDbExecutor(): ThreadPoolExecutor {
    // two threads; further tasks wait in the queue instead of being rejected
    return ThreadPoolExecutor(
        2,
        2,
        60L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
        NamedThreadFactory("navauth-db"),
      )
      .apply { allowCoreThreadTimeOut(true) }
  }
}
