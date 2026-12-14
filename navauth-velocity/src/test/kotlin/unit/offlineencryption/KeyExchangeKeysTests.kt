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
package unit.offlineencryption

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.security.KeyFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.HexFormat
import javax.crypto.Cipher
import unit.offlineencryption.fake.FakeLoginInternals
import unit.offlineencryption.fake.KeyExchangeKeys

/**
 * The tests' own 26.4 key exchange ([KeyExchangeKeys], used by the fake client and the fake proxy)
 * gives exactly what vanilla Minecraft 26.4 gives: known answers of vanilla's own key exchange
 * classes (keys, signature, server id, IVs and the AES/CFB8 bytes of each side).
 */
class KeyExchangeKeysTests :
  FunSpec({
    val hex = HexFormat.of()
    val plaintext = "Velocity 26.4 known answer".toByteArray(Charsets.UTF_8)

    class Vector(
      val name: String,
      val serverName: String,
      val clientName: String,
      val protocol: Int,
      val salt: Long,
      val authenticate: Boolean,
      val serverPrivate: String,
      val serverPublic: String,
      val clientPublic: String,
      val signature: String,
      val serverId: String,
      val serverToClient: String,
      val clientToServer: String,
      val serverToClientIv: String,
      val clientToServerIv: String,
      val serverToClientCiphertext: String,
      val clientToServerCiphertext: String,
    )

    listOf(
        Vector(
          "told not to authenticate (protocol 778)",
          "server",
          "jeb_",
          778,
          -6066532066870390270L,
          false,
          "302e020100300506032b656e0422042086a5435e64e5147b0b69c2196f8487bf38c712565899d24b422805e7" +
            "a265a617",
          "302a300506032b656e032100613def833aa695f6230f4af2aff7b04a2808d9dbfe72f7abd5a62e1bbc9cae1e",
          "302a300506032b656e032100c7e04f4d9e5fc4a8be68ef5cc5fd3284d2b2979fd65eee51c662750daff4912a",
          "4687badc15ec05eba3e9d58bf374f9f58a81d2b33104ccf96c64eb0fe7693c95",
          "7CVI49CH73VC35CK9GSSPT1SKODQMFNMIPUDHB2R",
          "bfc18072ffc000dfc11d396e152eb3ff",
          "cb01a8fcd46a15435ecab7f39b4dcee5",
          "d9c89dcf53074fdc8ca632eeb89e73f1",
          "33795b90bd6bc2b1798aa680a0d814a8",
          "2910000c58f24830980113b3d63bee8cdfde90fd0ecfb30dfc6d",
          "fe87bd0aa8e81ab37a6e79d10d98de94604db18c6321e6d03fc6",
        ),
        Vector(
          "told to authenticate (a pre-release protocol)",
          "server",
          "Notch",
          1073742174,
          81985529216486895L,
          true,
          "302e020100300506032b656e042204205478c5613ba5000d00189e7f8daaf69f92294f8cd2cbf552f618108e" +
            "dc7958db",
          "302a300506032b656e0321009ae55a19e16e7cca1090d28a0a0bfdf3f6520baa21396b47f6c5d674a5223700",
          "302a300506032b656e0321000c3663bd4d628c6631ddced483ebb76e191ef4fde62c542d8b2c188f2879296b",
          "3eefb2ea1d95bb3bd207aa58f9a88b945f48be3e53e495c48c8efac18d9d6360",
          "0TE8IQADBPBPAVDLKLA1GAB3RV2I4SMO70PVR0KT",
          "3c66b44c0119a5559cc5b953c65f4a3e",
          "2c2b3e679fc77fe1b5a8e5d2664357be",
          "5a1715088275f81730b426785b2fdfd3",
          "ac4217eb7a356e779a4f3003b45f6c56",
          "81fb4e4676a3b50bfbb87fd71a057e43e332065b238d2b3db420",
          "56c76158ed4885db198b9fc2700773d6ebe4367bf88337e22ece",
        ),
      )
      .forEach { v ->
        test("vanilla's known answer, ${v.name}") {
          val serverPrivate =
            KeyFactory.getInstance("XDH")
              .generatePrivate(PKCS8EncodedKeySpec(hex.parseHex(v.serverPrivate)))
          val keys =
            KeyExchangeKeys.derive(
              KeyExchangeKeys.sharedSecret(
                serverPrivate,
                KeyExchangeKeys.publicKey(hex.parseHex(v.clientPublic)),
              ),
              v.serverName,
              hex.parseHex(v.serverPublic),
              v.clientName,
              hex.parseHex(v.clientPublic),
              v.protocol,
              v.salt,
              v.authenticate,
            )

          hex.formatHex(keys.signature) shouldBe v.signature
          keys.serverId shouldBe v.serverId
          hex.formatHex(keys.serverToClient) shouldBe v.serverToClient
          hex.formatHex(keys.clientToServer) shouldBe v.clientToServer
          hex.formatHex(keys.serverToClientIv) shouldBe v.serverToClientIv
          hex.formatHex(keys.clientToServerIv) shouldBe v.clientToServerIv

          // each side's AES/CFB8 bytes
          val serverSends =
            FakeLoginInternals.aes(Cipher.ENCRYPT_MODE, keys.serverToClient, keys.serverToClientIv)
          hex.formatHex(serverSends.update(plaintext)) shouldBe v.serverToClientCiphertext
          val clientSends =
            FakeLoginInternals.aes(Cipher.ENCRYPT_MODE, keys.clientToServer, keys.clientToServerIv)
          hex.formatHex(clientSends.update(plaintext)) shouldBe v.clientToServerCiphertext
        }
      }

    test("base32hex as RFC 4648 defines it") {
      KeyExchangeKeys.base32Hex("fooba".toByteArray()) shouldBe "CPNMUOJ1"
      KeyExchangeKeys.base32Hex(ByteArray(5) { -1 }) shouldBe "VVVVVVVV"
    }
  })
