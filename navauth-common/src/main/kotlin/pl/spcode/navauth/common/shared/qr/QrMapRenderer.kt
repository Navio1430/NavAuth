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

package pl.spcode.navauth.common.shared.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Draws a QR code on the 128×128 colour grid of a Minecraft map, as large as possible: the squares
 * get the most pixels that fit, and among the error correction levels that keep that size the
 * highest one is used (more of the code may be hidden or blurred and still scan).
 */
object QrMapRenderer {

  /** A map is 128×128 pixels. */
  const val MAP_SIZE = 128

  // map colour = base colour * 4 + shade; shade 2 is the unshaded colour
  const val WHITE: Byte = (8 * 4 + 2).toByte() // SNOW: 255,255,255
  const val BLACK: Byte = (29 * 4 + 2).toByte() // COLOR_BLACK: 25,25,25

  /** White border in QR squares; the rest of the map around the code is white as well. */
  private const val QUIET_ZONE = 1

  /** Strongest first: on equal square size the stronger level wins. */
  private val LEVELS =
    listOf(
      ErrorCorrectionLevel.H,
      ErrorCorrectionLevel.Q,
      ErrorCorrectionLevel.M,
      ErrorCorrectionLevel.L,
    )

  class Rendered(
    /** Row by row, [MAP_SIZE] × [MAP_SIZE] map colours. */
    val pixels: ByteArray,
    val errorCorrection: ErrorCorrectionLevel,
    /** QR squares per side, quiet zone included. */
    val modules: Int,
    val pixelsPerModule: Int,
  )

  /** @throws IllegalArgumentException when [data] does not fit on a map at all */
  fun render(data: String): Rendered {
    var best: Pair<ErrorCorrectionLevel, BitMatrix>? = null
    var bestScale = 0
    for (level in LEVELS) {
      val matrix = encode(data, level) ?: continue
      val scale = MAP_SIZE / maxOf(matrix.width, matrix.height)
      if (scale > bestScale) {
        best = level to matrix
        bestScale = scale
      }
    }
    val (level, matrix) =
      requireNotNull(best?.takeIf { bestScale > 0 }) { "QR code does not fit on a map" }

    val size = matrix.width
    val offset = (MAP_SIZE - size * bestScale) / 2
    val pixels = ByteArray(MAP_SIZE * MAP_SIZE) { WHITE }
    for (y in 0 until size) {
      for (x in 0 until size) {
        if (!matrix.get(x, y)) continue
        for (dy in 0 until bestScale) {
          val row = (offset + y * bestScale + dy) * MAP_SIZE + offset + x * bestScale
          pixels.fill(BLACK, row, row + bestScale)
        }
      }
    }
    return Rendered(pixels, level, size, bestScale)
  }

  private fun encode(data: String, level: ErrorCorrectionLevel): BitMatrix? =
    try {
      val hints =
        mapOf(EncodeHintType.ERROR_CORRECTION to level, EncodeHintType.MARGIN to QUIET_ZONE)
      // size 1: one matrix cell per QR square
      QRCodeWriter().encode(data, BarcodeFormat.QR_CODE, 1, 1, hints)
    } catch (_: WriterException) {
      null
    }
}
