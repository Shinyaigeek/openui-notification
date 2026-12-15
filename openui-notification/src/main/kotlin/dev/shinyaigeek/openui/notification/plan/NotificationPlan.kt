package dev.shinyaigeek.openui.notification.plan

import dev.shinyaigeek.openui.notification.runtime.Interaction

/**
 * One notification, as data: everything the shade will show for a frame and everything a tap or
 * a reply in it will do. It holds no Android type, so the function that produces it ([lower]) is
 * tested on a JVM, and the adapter that turns it into a `Notification` has nothing left to decide.
 */
data class NotificationPlan(
    /** The bold first line. Null leaves the line to the app's name in the header. */
    val title: String?,
    /** The one line shown while the notification is collapsed. */
    val text: String?,
    /** What the expanded notification shows under the title. */
    val body: Body,
    val phase: Phase,
    /** What the person last said, shown back to them while [phase] is [Phase.Thinking]. */
    val said: String?,
    val actions: Actions,
    /** What the frame holds that this plan does not show. Empty means nothing was left out. */
    val omissions: List<Omission>,
) {
    /** A progress bar runs whenever the answer on screen is not the final word. */
    val busy: Boolean get() = phase != Phase.Settled
}

enum class Phase {
    /** The answer is still arriving. Nothing can be pressed yet: an action plan may be half written. */
    Streaming,

    /** The answer is complete and a query it needs is still fetching. */
    Loading,

    /** The person replied or pressed a button that asks the assistant, and the host has not started the next answer. */
    Thinking,

    Settled,
}

/** The expanded content, by the platform template that draws it. */
sealed interface Body {
    /** Title and text only. */
    data object None : Body

    /** One run of text (`BigTextStyle`). */
    data class BigText(val text: RichText) : Body

    /** Short lines, one under another (`InboxStyle`). */
    data class Inbox(val lines: List<RichText>) : Body

    /** The exchange so far, the person's turns and the assistant's (`MessagingStyle`). Oldest first. */
    data class Messaging(val messages: List<Message>) : Body

    /** One picture with a line under it (`BigPictureStyle`). */
    data class BigPicture(val picture: Picture, val caption: String?) : Body

    /** A column of blocks, drawn as `RemoteViews` inside the system's frame (`DecoratedCustomViewStyle`). */
    data class Custom(val blocks: List<Block>) : Body
}

data class Message(val fromPerson: Boolean, val text: String)

sealed interface Picture {
    /** Fetched by the adapter: `http`, `https` or a `data:` URI. [alt] is drawn when it cannot be loaded. */
    data class Image(val src: String, val alt: String?) : Picture

    /** Painted by the adapter. */
    data class Drawn(val chart: Chart, val alt: String) : Picture
}

enum class Tone { Neutral, Info, Success, Warning, Danger }

/** One row of a [Body.Custom]. Every block has a height the lowering can know in advance. */
sealed interface Block {
    enum class Size { Small, Body, Large, Title }

    /** At most [maxLines] lines; the view ends with an ellipsis when the text is longer. */
    data class Text(val text: RichText, val size: Size = Size.Body, val maxLines: Int) : Block

    data class Callout(val tone: Tone, val title: String?, val text: RichText, val maxLines: Int) : Block

    data class Code(val text: String, val maxLines: Int) : Block

    data class Tags(val tags: List<Tag>) : Block {
        data class Tag(val text: String, val tone: Tone = Tone.Neutral)
    }

    data class Steps(val steps: List<Step>) : Block {
        data class Step(val title: String, val detail: String?)
    }

    /** [rows] hold one string per column of [header]. [numeric] columns are right-aligned. */
    data class Table(val header: List<String>, val rows: List<List<String>>, val numeric: List<Boolean>) : Block

    data class Image(val picture: Picture, val heightDp: Int) : Block

    data object Rule : Block

    /** Two or three short columns side by side. A cell holds blocks, never another [Columns]. */
    data class Columns(val cells: List<List<Block>>) : Block

    /** A text or choice field that has a value, or an error to show. */
    data class Field(val label: String, val value: String?, val error: String?) : Block

    /** A checkbox, switch or radio row. [tap] is null while nothing can be pressed. */
    data class Toggle(val label: String, val detail: String?, val kind: Kind, val on: Boolean, val tap: Gesture?) : Block {
        enum class Kind { Check, Switch }
    }

    /** A slider as a value with a step down and a step up: the shade cannot track a drag. */
    data class Stepper(val label: String, val value: String, val fraction: Float, val down: Gesture?, val up: Gesture?) : Block

    /** A row of things to tap inside the body: tabs, a pager, an accordion header, buttons that found no action slot. */
    data class Taps(val items: List<Tap>, val style: Style) : Block {
        enum class Style { Tabs, Buttons, Pager, Disclosure }

        data class Tap(val label: String, val selected: Boolean = false, val gesture: Gesture?)
    }
}

/** What a tap does. It is data, because it rides in a PendingIntent to a process that may not exist yet. */
sealed interface Gesture {
    /** Dispatched into the session by the library's receiver, in order. The shade stays open. */
    data class Dispatch(val interactions: List<Interaction>) : Gesture {
        init {
            require(interactions.isNotEmpty()) { "a gesture dispatches at least one interaction" }
        }

        constructor(interaction: Interaction) : this(listOf(interaction))
    }

    /**
     * Opens a link. This is an activity PendingIntent, not a broadcast: an app may not start an
     * activity from the receiver of a notification action (measured, see the README), so a link the
     * session would open after the fact would never open.
     */
    data class OpenUrl(val url: String) : Gesture
}

data class TapAction(val label: String, val gesture: Gesture)

/** Where the words of a reply go. A reply always has one of these: text with nowhere to land is not a plan. */
sealed interface ReplyTarget {
    /**
     * Into a field of the program, as `Interaction.SetField` would write it. [then] is pressed right
     * after, with the form's validation: it is the submit button the reply stands in for.
     */
    data class Field(val node: String, val prop: String = "value", val componentType: String? = null, val then: Interaction.Press? = null) : ReplyTarget

    /** To the assistant, as the next user turn (`@ToAssistant` with the typed text as the message). */
    data object Assistant : ReplyTarget
}

/** What the person may answer with. */
sealed interface ReplyInput {
    /** Free text from the keyboard. */
    data class Text(val hint: String?) : ReplyInput

    /** One of [options], offered as chips. The keyboard is not offered. */
    data class Choices(val options: List<Option>) : ReplyInput {
        init {
            require(options.isNotEmpty()) { "a choice needs at least one option" }
        }
    }

    /** [label] is what the chip says; [value] is what is stored. */
    data class Option(val label: String, val value: String)
}

data class ReplyAction(val label: String, val input: ReplyInput, val target: ReplyTarget)

/**
 * The action row: at most one reply and, with it, at most [Max] actions in all. The constructor
 * is the only way in, so a plan with a fourth action cannot be built.
 */
class Actions(val reply: ReplyAction? = null, val taps: List<TapAction> = emptyList()) {
    init {
        require(size <= Max) { "the shade shows $Max actions, not $size" }
    }

    val size: Int get() = taps.size + if (reply == null) 0 else 1

    override fun equals(other: Any?) = other is Actions && other.reply == reply && other.taps == taps
    override fun hashCode() = 31 * reply.hashCode() + taps.hashCode()
    override fun toString() = "Actions(reply=$reply, taps=$taps)"

    companion object {
        /** Measured on API 34 and 36: a notification with five actions shows three. */
        const val Max = 3
        val None = Actions()
    }
}

/** Something the frame holds that the notification does not show. */
data class Omission(val what: What, val count: Int) {
    enum class What {
        /** Top-level blocks under the last one that fits. */
        Blocks,

        /** Lines of text cut from the end of a block that was only partly shown. */
        Lines,

        /** Table rows past the row limit. */
        Rows,

        /** Table columns past the column limit. */
        Columns,

        /** Pictures of a gallery after the first. */
        Pictures,

        /** Options of a choice past what the chip row holds. The default lowering draws such a choice as taps instead. */
        Choices,

        /** Fields the shade cannot ask for: a date, or a field after the one being asked. */
        Fields,

        /** Components of the program's library that have no lowering here. */
        Components,
    }
}
