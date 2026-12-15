package dev.shinyaigeek.openui.notification.plan

/**
 * The height of every block of a custom body, in dp. The lowering budgets with these numbers and
 * the layouts under `res/layout/openui_notification_*.xml` are written to them: a text view sets
 * its line height, a row its height. Change one side and the other must follow.
 */
internal object Metrics {
    /** Space under every block. */
    const val Gap = 6f
    const val CalloutPad = 8f
    const val CodePad = 6f
    const val ColumnGap = 8f
    const val TagRow = 24f
    const val TableHeader = 18f
    const val TableRow = 22f
    const val FieldRow = 20f
    const val ErrorRow = 16f
    const val ToggleRow = 28f
    const val DetailRow = 16f
    const val StepTitle = 20f
    const val StepGap = 4f
    const val StepperBar = 28f
    const val TapRow = 32f
    const val Rule = 9f
    /** The line that shows what the person said while the assistant is thinking. */
    const val SaidRow = 24f
    /** The progress bar a custom body draws for itself while the answer is not final. */
    const val BusyRow = 10f
    const val CodeSp = 12f
    const val CalloutSp = 13f
    const val TagSp = 11f
    /** Padding and margin a tag adds to its text. */
    const val TagChrome = 20f
    /** Padding and margin a reply chip adds to its label (measured against the chips of API 34). */
    const val ChipChrome = 40f
    const val ChipSp = 14f
    /** Text size of a tap button in the body, and the padding and margin it adds (openui_notification_tap_button.xml). */
    const val TapSp = 13f
    const val TapChrome = 22f

    fun sp(size: Block.Size): Float = when (size) {
        Block.Size.Small -> 12f
        Block.Size.Body -> 14f
        Block.Size.Large -> 18f
        Block.Size.Title -> 16f
    }

    fun lineHeight(size: Block.Size): Float = when (size) {
        Block.Size.Small -> 16f
        Block.Size.Body -> 20f
        Block.Size.Large -> 24f
        Block.Size.Title -> 22f
    }

    const val CalloutLine = 18f
    const val CodeLine = 16f
}
