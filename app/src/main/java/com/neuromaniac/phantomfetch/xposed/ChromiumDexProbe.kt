package com.neuromaniac.phantomfetch.xposed

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

/**
 * Pure-JVM DEX scanner that finds:
 *  1. Chromium's obfuscated cookie-commit helper via its trace marker string
 *     `"ProfileManagerUtils.commitPendingWritesForAllProfiles"` (capped to `<= 48` code units
 *     so an inlined lifecycle method like `onPause` is never invoked).
 *  2. Chromium's major version (supporting Chrome-style `139.0.x.y` and Brave-style `159.1.101.63`
 *     version strings) to reconstruct the reduced User-Agent header.
 *
 * Adapted from Najip/DownRoute (DexProbe.java, GPL-3.0):
 * https://github.com/Najip/DownRoute
 */
object ChromiumDexProbe {

    const val FLUSH_MARKER = "ProfileManagerUtils.commitPendingWritesForAllProfiles"
    const val MAX_FLUSH_SIZE_UNITS = 48

    private val CHROME_VERSION = Regex("^(\\d{2,3})\\.\\d+\\.\\d+\\.\\d+$")
    private val CHROMIUM_PRODUCT = Regex("^(\\d{3})\\.0\\.\\d{4,5}\\.\\d{1,4}$")
    private val DEX_NAME = Regex("classes\\d*\\.dex")

    data class ProbeResult(
        var flushClass: String? = null,
        var flushMethod: String = "",
        var flushStatic: Boolean = false,
        var major: Int = 0,
        internal var majorFromName: Int = 0,
        internal var braveStyle: Int = 0,
        internal var productStyle: Int = 0,
        internal var flushSize: Int = Int.MAX_VALUE,
    )

    fun scanApks(apkPaths: List<String>, versionName: String?): ProbeResult {
        val out = ProbeResult()
        if (versionName != null) {
            CHROME_VERSION.matchEntire(versionName)?.let {
                out.majorFromName = it.groupValues[1].toIntOrNull() ?: 0
            }
        }
        for (apk in apkPaths) {
            runCatching {
                ZipFile(apk).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (!DEX_NAME.matches(entry.name)) continue
                        zip.getInputStream(entry).use { input ->
                            scanDex(readAll(input, entry.size), versionName, out)
                        }
                    }
                }
            }
        }
        finalizeResult(out)
        return out
    }

    internal fun finalizeResult(out: ProbeResult) {
        out.major = when {
            out.majorFromName > 0 -> out.majorFromName
            out.braveStyle > 0 -> out.braveStyle
            else -> out.productStyle
        }
    }

    internal fun scanDex(d: ByteArray, versionName: String?, out: ProbeResult) {
        runCatching {
            val stringIdsSize = i32(d, 0x38)
            val stringIdsOff = i32(d, 0x3C)
            val typeIdsOff = i32(d, 0x44)
            val protoIdsOff = i32(d, 0x4C)
            val methodIdsOff = i32(d, 0x5C)
            val classDefsSize = i32(d, 0x60)
            val classDefsOff = i32(d, 0x64)

            val marker = FLUSH_MARKER.toByteArray(StandardCharsets.US_ASCII)
            val braveSuffix = versionName?.let { ".$it" }
            var markerIdx = -1

            for (i in 0 until stringIdsSize) {
                val pos = intArrayOf(i32(d, stringIdsOff + i * 4))
                val len = uleb(d, pos)
                val p = pos[0]
                if (len == marker.size && matchesBytes(d, p, marker)) {
                    markerIdx = i
                } else if (out.majorFromName == 0 && len in 7..24 && d[p] in '0'.code.toByte()..'9'.code.toByte()) {
                    val s = readMutf8(d, p)
                    if (braveSuffix != null && s.endsWith(braveSuffix)) {
                        val head = s.removeSuffix(braveSuffix)
                        if (head.length in 2..3 && head.all { it.isDigit() }) {
                            out.braveStyle = head.toIntOrNull() ?: out.braveStyle
                        }
                    }
                    CHROMIUM_PRODUCT.matchEntire(s)?.let { m ->
                        val v = m.groupValues[1].toIntOrNull() ?: 0
                        if (v > out.productStyle) out.productStyle = v
                    }
                }
            }
            if (markerIdx < 0) return

            for (c in 0 until classDefsSize) {
                val classDataOff = i32(d, classDefsOff + c * 32 + 24)
                if (classDataOff == 0) continue
                val pos = intArrayOf(classDataOff)
                val staticFields = uleb(d, pos)
                val instanceFields = uleb(d, pos)
                val directMethods = uleb(d, pos)
                val virtualMethods = uleb(d, pos)
                repeat(staticFields + instanceFields) {
                    uleb(d, pos)
                    uleb(d, pos)
                }
                for (list in 0..1) {
                    val count = if (list == 0) directMethods else virtualMethods
                    var methodIdx = 0
                    repeat(count) {
                        methodIdx += uleb(d, pos)
                        val access = uleb(d, pos)
                        val codeOff = uleb(d, pos)
                        if (codeOff == 0) return@repeat
                        val insnsSize = i32(d, codeOff + 12)
                        if (insnsSize > MAX_FLUSH_SIZE_UNITS || insnsSize >= out.flushSize) return@repeat
                        if (!loadsString(d, codeOff + 16, insnsSize, markerIdx)) return@repeat
                        considerFlushMethod(
                            d = d,
                            methodIdsOff = methodIdsOff,
                            typeIdsOff = typeIdsOff,
                            protoIdsOff = protoIdsOff,
                            stringIdsOff = stringIdsOff,
                            methodIdx = methodIdx,
                            isStatic = (access and 0x8) != 0,
                            size = insnsSize,
                            out = out,
                        )
                    }
                }
            }
        }
    }

    private fun loadsString(d: ByteArray, insns: Int, units: Int, idx: Int): Boolean {
        var k = 0
        while (k + 1 < units) {
            val op = d[insns + k * 2].toInt() and 0xFF
            if (op == 0x1A && u16(d, insns + (k + 1) * 2) == idx) return true
            if (op == 0x1B && k + 2 < units && i32(d, insns + (k + 1) * 2) == idx) return true
            k++
        }
        return false
    }

    private fun considerFlushMethod(
        d: ByteArray,
        methodIdsOff: Int,
        typeIdsOff: Int,
        protoIdsOff: Int,
        stringIdsOff: Int,
        methodIdx: Int,
        isStatic: Boolean,
        size: Int,
        out: ProbeResult,
    ) {
        val m = methodIdsOff + methodIdx * 8
        val classIdx = u16(d, m)
        val protoIdx = u16(d, m + 2)
        val nameIdx = i32(d, m + 4)
        val shortyIdx = i32(d, protoIdsOff + protoIdx * 12)
        if (dexString(d, stringIdsOff, shortyIdx) != "V") return
        val name = dexString(d, stringIdsOff, nameIdx)
        if (name.startsWith("<")) return
        val descriptor = dexString(d, stringIdsOff, i32(d, typeIdsOff + classIdx * 4))
        if (!descriptor.startsWith("L") || !descriptor.endsWith(";")) return
        out.flushClass = descriptor.substring(1, descriptor.length - 1).replace('/', '.')
        out.flushMethod = name
        out.flushStatic = isStatic
        out.flushSize = size
    }

    private fun dexString(d: ByteArray, stringIdsOff: Int, idx: Int): String {
        val pos = intArrayOf(i32(d, stringIdsOff + idx * 4))
        uleb(d, pos)
        return readMutf8(d, pos[0])
    }

    private fun readMutf8(d: ByteArray, start: Int): String {
        var end = start
        while (end < d.size && d[end] != 0.toByte()) end++
        return String(d, start, end - start, StandardCharsets.UTF_8)
    }

    private fun matchesBytes(d: ByteArray, off: Int, target: ByteArray): Boolean {
        if (off + target.size > d.size) return false
        for (i in target.indices) {
            if (d[off + i] != target[i]) return false
        }
        return true
    }

    private fun readAll(input: InputStream, hint: Long): ByteArray {
        val cap = if (hint in 1..64_000_000L) hint.toInt() else 65536
        val buf = ByteArrayOutputStream(cap)
        val tmp = ByteArray(16384)
        while (true) {
            val n = input.read(tmp)
            if (n <= 0) break
            buf.write(tmp, 0, n)
        }
        return buf.toByteArray()
    }

    private fun uleb(d: ByteArray, pos: IntArray): Int {
        var result = 0
        var shift = 0
        while (true) {
            val b = d[pos[0]++].toInt() and 0xFF
            result = result or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
    }

    private fun u16(d: ByteArray, off: Int): Int =
        (d[off].toInt() and 0xFF) or ((d[off + 1].toInt() and 0xFF) shl 8)

    private fun i32(d: ByteArray, off: Int): Int =
        (d[off].toInt() and 0xFF) or
            ((d[off + 1].toInt() and 0xFF) shl 8) or
            ((d[off + 2].toInt() and 0xFF) shl 16) or
            ((d[off + 3].toInt() and 0xFF) shl 24)
}
