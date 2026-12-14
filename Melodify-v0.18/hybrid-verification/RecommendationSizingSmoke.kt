package com.aniket.melodify.app.data.hybrid
fun main() {
    val sizes = listOf(0,50,51,100,101,250,251,500,501,1000,1001,2000,2001)
    val expected = listOf(10,10,20,20,30,30,50,50,75,75,100,100,120)
    sizes.zip(expected).forEach { (size, count) ->
        check(RecommendationSizing.cubicAdaptiveCount(size) == count)
        check(RecommendationSizing.quickPicks(size) in 30..50)
        check(RecommendationSizing.freshFinds(size) in 24..40)
    }
    println("13 boundary cases passed (39 checks): adaptive recommendations, Quick Picks and Fresh Finds caps.")
}
