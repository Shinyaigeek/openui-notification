package dev.shinyaigeek.openui.notification.plan

/**
 * How much a notification holds. The defaults are what an API 34 emulator (1080 x 2400, 420 dpi)
 * showed, taking the smaller number where API 36 showed more; `tools/probe.sh` is how they were
 * measured and the README lists each with its evidence. They are parameters, not constants,
 * because another screen or another system UI will differ.
 */
data class Limits(
    /** Action slots, a reply included. Never above [Actions.Max]. */
    val actions: Int = Actions.Max,
    /** The width of the expanded content, in dp. */
    val widthDp: Float = 291f,
    /** The height of an expanded custom view when the notification has no action row. */
    val heightDp: Float = 288f,
    /** What the action row takes from [heightDp]. */
    val actionRowDp: Float = 40f,
    /** Lines of body text `BigTextStyle` shows. */
    val bigTextLines: Int = 10,
    /** Lines `InboxStyle` shows, without and with an action row. */
    val inboxLines: Int = 7,
    val inboxLinesWithActions: Int = 6,
    /** Turns of the exchange kept in a `MessagingStyle` body. */
    val messages: Int = 6,
    val tableRows: Int = 6,
    val tableColumns: Int = 3,
    /** Chips are laid out in one row of [widthDp]; this caps them before the width does. */
    val choices: Int = 4,
    /** Characters of a collapsed line or a title before the lowering cuts it. */
    val lineChars: Int = 160,
    /** The scale the person set for text. It stretches every line the lowering budgets. */
    val fontScale: Float = 1f,
    val measure: TextMeasure = TextMeasure.Estimate,
) {
    init {
        require(actions in 0..Actions.Max) { "the shade shows at most ${Actions.Max} actions" }
    }

    companion object {
        val Default = Limits()
    }
}
