package dev.petfeeder.app.core

/** Compares "1.2.3" / "v1.2.3" numerically (same as frontend/src/lib/github.ts compareSemver). */
fun compareSemver(a: String, b: String): Int {
    fun parts(s: String) = s.removePrefix("v").split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
    val pa = parts(a)
    val pb = parts(b)
    for (i in 0 until 3) {
        val d = pa.getOrElse(i) { 0 } - pb.getOrElse(i) { 0 }
        if (d != 0) return d
    }
    return 0
}
