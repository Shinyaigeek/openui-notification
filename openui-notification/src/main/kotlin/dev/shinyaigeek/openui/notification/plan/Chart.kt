package dev.shinyaigeek.openui.notification.plan

/** A chart as plain data. The adapter paints it to a bitmap, because the shade has no canvas to give. */
sealed interface Chart {
    data class Series(val name: String, val values: List<Double>)

    data class Dots(val name: String, val points: List<Triple<Double, Double, Double?>>)

    data class Bars(val labels: List<String>, val series: List<Series>, val stacked: Boolean, val horizontal: Boolean) : Chart
    data class Lines(val labels: List<String>, val series: List<Series>, val curve: String, val filled: Boolean) : Chart
    data class Radar(val labels: List<String>, val series: List<Series>) : Chart
    data class Pie(val labels: List<String>, val values: List<Double>, val donut: Boolean, val half: Boolean) : Chart
    data class Radial(val labels: List<String>, val values: List<Double>) : Chart
    data class StackedBar(val labels: List<String>, val values: List<Double>) : Chart
    data class Scatter(val sets: List<Dots>) : Chart
}
