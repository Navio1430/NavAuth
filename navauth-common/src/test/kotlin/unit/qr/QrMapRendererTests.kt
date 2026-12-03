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

package unit.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import pl.spcode.navauth.common.shared.qr.QRCodeGenerator
import pl.spcode.navauth.common.shared.qr.QrMapRenderer
import pl.spcode.navauth.common.shared.qr.QrMapRenderer.MAP_SIZE

class QrMapRendererTests :
  FunSpec({
    val secret = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP"
    val uri = QRCodeGenerator.otpAuthUri("Steve", secret, "NAVAUTH")

    /** Reads the map back the way a phone would (map colours as grey levels). */
    fun decode(pixels: ByteArray): String {
      val rgb =
        IntArray(pixels.size) { if (pixels[it] == QrMapRenderer.BLACK) 0x191919 else 0xFFFFFF }
      val source = RGBLuminanceSource(MAP_SIZE, MAP_SIZE, rgb)
      return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
    }

    fun squaresPerSide(level: ErrorCorrectionLevel, data: String) =
      QRCodeWriter()
        .encode(
          data,
          BarcodeFormat.QR_CODE,
          1,
          1,
          mapOf(EncodeHintType.ERROR_CORRECTION to level, EncodeHintType.MARGIN to 1),
        )
        .width

    test("the map holds the code, readable, within 128x128") {
      val rendered = QrMapRenderer.render(uri)

      rendered.pixels.size shouldBe MAP_SIZE * MAP_SIZE
      (rendered.modules * rendered.pixelsPerModule) shouldBeLessThanOrEqual MAP_SIZE
      decode(rendered.pixels) shouldBe uri
    }

    test("largest squares first, then the strongest error correction that keeps them") {
      val rendered = QrMapRenderer.render(uri)
      val best = ErrorCorrectionLevel.entries.maxOf { MAP_SIZE / squaresPerSide(it, uri) }
      rendered.pixelsPerModule shouldBe best

      val strongestFirst =
        listOf(
          ErrorCorrectionLevel.H,
          ErrorCorrectionLevel.Q,
          ErrorCorrectionLevel.M,
          ErrorCorrectionLevel.L,
        )
      for (level in strongestFirst.takeWhile { it != rendered.errorCorrection }) {
        // every stronger level would draw smaller squares
        (MAP_SIZE / squaresPerSide(level, uri) < best) shouldBe true
      }
    }

    test("the longest account name and issuer still get at least 2 pixels per square") {
      val longest =
        QRCodeGenerator.otpAuthUri(
          "A".repeat(QRCodeGenerator.MAX_ACCOUNT_NAME_LENGTH),
          secret,
          "I".repeat(QRCodeGenerator.MAX_ISSUER_LENGTH),
        )

      val rendered = QrMapRenderer.render(longest)

      rendered.pixelsPerModule shouldBeGreaterThanOrEqual 2
      decode(rendered.pixels) shouldBe longest
    }

    test("the URI percent-encodes names, keeps an issuer prefix and cuts at the maximum") {
      QRCodeGenerator.otpAuthUri("My Server:Steve", secret, "My Server & Co") shouldBe
        "otpauth://totp/My%20Server:Steve?secret=$secret&issuer=My%20Server%20%26%20Co"

      val cut = QRCodeGenerator.otpAuthUri("A".repeat(100), secret, "I".repeat(100))
      cut shouldBe
        "otpauth://totp/${"A".repeat(QRCodeGenerator.MAX_ACCOUNT_NAME_LENGTH)}?secret=$secret" +
          "&issuer=${"I".repeat(QRCodeGenerator.MAX_ISSUER_LENGTH)}"
    }

    test("data that cannot fit on a map is refused") {
      shouldThrow<IllegalArgumentException> { QrMapRenderer.render("x".repeat(3000)) }
    }
  })
