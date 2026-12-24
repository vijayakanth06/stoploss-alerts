package com.stoploss.core
import kotlin.test.Test
import kotlin.test.assertEquals
class QaSim {
    @Test fun volatileGapDown() {
        for (vol in listOf(0.5, 1.0, 1.5)) for (srcCount in listOf(1, 3)) {
            val rnd = java.util.Random(7); val delays = mutableListOf<Int>()
            repeat(500) {
                var now = 1_000_000L; val fl = QuoteFilter { now }
                fl.check(Quote("X", 1000.0, now, "Y"))
                var price = 900.0; var k = 0; var got = -1
                while (k < 90) { now += 20; k++
                    val src = listOf("Y", "N", "G")[if (srcCount == 1) 0 else k % 3]
                    if (fl.check(Quote("X", price, now, src)) != null) { got = k; break }
                    price *= 1 + rnd.nextGaussian() * vol / 100 }
                delays += got
            }
            val miss = delays.count { it < 0 }; val ok = delays.filter { it >= 0 }.sorted()
            assertEquals(0, miss, "a 10% gap must always be accepted")
            println("gap -10%, move ${vol}%/check, sources=$srcCount: never accepted in 30 min ${miss}/500, median checks ${ok.getOrNull(ok.size/2)}, p90 ${ok.getOrNull(ok.size*9/10)}")
        }
    }
}
