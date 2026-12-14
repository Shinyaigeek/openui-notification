package dev.shinyaigeek.openui.notification.internal

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import dev.shinyaigeek.openui.notification.OpenUINotificationReceiver
import dev.shinyaigeek.openui.notification.Presentation
import dev.shinyaigeek.openui.notification.R
import dev.shinyaigeek.openui.notification.plan.Block
import dev.shinyaigeek.openui.notification.plan.Body
import dev.shinyaigeek.openui.notification.plan.Gesture
import dev.shinyaigeek.openui.notification.plan.Metrics
import dev.shinyaigeek.openui.notification.plan.NotificationPlan
import dev.shinyaigeek.openui.notification.plan.Phase
import dev.shinyaigeek.openui.notification.plan.Picture
import dev.shinyaigeek.openui.notification.plan.ReplyInput
import dev.shinyaigeek.openui.notification.plan.RichText
import dev.shinyaigeek.openui.notification.plan.Tone

/**
 * Turns a [NotificationPlan] into a `Notification`. It decides nothing: every choice was made by
 * the lowering, and what is left here is the platform's vocabulary (styles, RemoteViews,
 * PendingIntents, bitmaps).
 */
internal class Renderer(private val context: Context, private val key: String, private val presentation: Presentation, private val answer: Int) {
    private val density = context.resources.displayMetrics.density
    private val fontScale = context.resources.configuration.fontScale
    private val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private var bodySlot = FirstBodySlot

    suspend fun build(plan: NotificationPlan, sequence: Long, alert: Boolean, customize: (NotificationCompat.Builder) -> Unit): Notification {
        val builder = NotificationCompat.Builder(context, presentation.channelId)
            .setSmallIcon(presentation.smallIcon)
            .setContentTitle(plan.title)
            .setContentText(plan.text ?: plan.said?.let { context.getString(R.string.openui_notification_said, it) })
            .setSubText(status(plan))
            // An update must not ring again: a stream is dozens of updates of one notification.
            .setOnlyAlertOnce(!alert)
            .setOngoing(plan.phase == Phase.Streaming)
            .setContentIntent(presentation.contentIntent)
            .setAutoCancel(presentation.contentIntent != null)
            .setDeleteIntent(broadcast(DismissSlot, Wire.Dismissed, mutable = false))
            .addExtras(Bundle().apply { putLong(Poster.SequenceExtra, sequence) })
        // The platform's bar only when there are no words yet: collapsed, it takes the place of the text line (seen on
        // API 34), and the words are the point. The header says what is happening either way. A custom body draws its own bar.
        if (plan.busy && plan.body !is Body.Custom && plan.text == null && plan.said == null) builder.setProgress(0, 0, true)
        if (plan.title == null && plan.text == null && plan.body == Body.None && !plan.busy) builder.setContentText(context.getString(R.string.openui_notification_nothing))

        body(builder, plan)

        plan.actions.reply?.let { reply ->
            val input = RemoteInput.Builder(ReplyKey).apply {
                when (val kind = reply.input) {
                    is ReplyInput.Text -> setLabel(kind.hint ?: reply.label)
                    is ReplyInput.Choices -> setLabel(reply.label).setChoices(kind.options.map { it.label }.toTypedArray<CharSequence>()).setAllowFreeFormInput(false)
                }
            }.build()
            // Mutable, because the system writes the words of the reply into this intent.
            builder.addAction(NotificationCompat.Action.Builder(0, reply.label, broadcast(ReplySlot, Wire.of(reply), mutable = true))
                .addRemoteInput(input).setAllowGeneratedReplies(false).build())
        }
        plan.actions.taps.forEachIndexed { i, tap -> builder.addAction(0, tap.label, pending(FirstActionSlot + i, tap.gesture)) }

        customize(builder)
        return builder.build()
    }

    /** The header line next to the app's name: what the notification is doing, and how much it left out. */
    private fun status(plan: NotificationPlan): String? {
        val doing = when (plan.phase) {
            Phase.Streaming -> context.getString(R.string.openui_notification_writing)
            Phase.Loading -> context.getString(R.string.openui_notification_loading)
            Phase.Thinking -> context.getString(R.string.openui_notification_thinking)
            Phase.Settled -> null
        }
        val leftOut = plan.omissions.sumOf { it.count }.takeIf { it > 0 }?.let { context.resources.getQuantityString(R.plurals.openui_notification_left_out, it, it) }
        return listOfNotNull(doing, leftOut).joinToString(" · ").ifEmpty { null }
    }

    private suspend fun body(builder: NotificationCompat.Builder, plan: NotificationPlan) {
        val said = plan.said?.let { context.getString(R.string.openui_notification_said, it) }
        when (val body = plan.body) {
            Body.None -> Unit
            is Body.BigText -> builder.setStyle(NotificationCompat.BigTextStyle().bigText(spanned(body.text)))
            is Body.Inbox -> builder.setStyle(NotificationCompat.InboxStyle().also { style ->
                body.lines.forEach { style.addLine(spanned(it)) }
                said?.let(style::addLine)
            })
            is Body.Messaging -> {
                val person = Person.Builder().setName(context.getString(R.string.openui_notification_you)).build()
                val assistant = Person.Builder().setName(presentation.title ?: context.getString(R.string.openui_notification_assistant)).build()
                // The template of a conversation has no title line of its own; this is where the answer's heading shows.
                // and, because this template draws neither the sub text nor a progress bar, what the notification is doing.
                val style = NotificationCompat.MessagingStyle(person)
                    .setConversationTitle(listOfNotNull(plan.title, status(plan)).joinToString(" · ").ifEmpty { null }).setGroupConversation(false)
                // The exchange carries no clock; the order is what matters, and it is kept by spacing the turns a second apart.
                val now = System.currentTimeMillis()
                body.messages.forEachIndexed { i, message ->
                    style.addMessage(message.text, now - (body.messages.size - 1 - i) * 1000L, if (message.fromPerson) null else assistant)
                }
                // The assistant's turn has begun and has no words yet.
                if (plan.phase == Phase.Thinking) style.addMessage("…", now + 1000L, assistant)
                builder.setStyle(style)
            }
            is Body.BigPicture -> {
                val bitmap = bitmap(body.picture, PictureWidthDp, PictureWidthDp / 2, PictureBytes, PictureInsetDp)
                val caption = said ?: body.caption
                if (bitmap != null) builder.setStyle(NotificationCompat.BigPictureStyle().bigPicture(bitmap).setSummaryText(caption))
                else builder.setStyle(NotificationCompat.BigTextStyle().bigText(listOfNotNull(alt(body.picture), caption).joinToString("\n")))
            }
            is Body.Custom -> {
                val pictures = count(body.blocks)
                val views = RemoteViews(context.packageName, R.layout.openui_notification_body)
                if (plan.busy) views.addView(R.id.openui_notification_body, RemoteViews(context.packageName, R.layout.openui_notification_busy))
                for (block in body.blocks) views.addView(R.id.openui_notification_body, view(block, if (pictures == 0) 0 else BodyBytes / pictures))
                if (said != null) views.addView(R.id.openui_notification_body, RemoteViews(context.packageName, R.layout.openui_notification_said).apply {
                    setTextViewText(R.id.openui_notification_said, said)
                })
                builder.setStyle(NotificationCompat.DecoratedCustomViewStyle()).setCustomBigContentView(views)
            }
        }
    }

    private fun count(blocks: List<Block>): Int = blocks.sumOf { block ->
        when (block) {
            is Block.Image -> 1
            is Block.Columns -> block.cells.sumOf(::count)
            else -> 0
        }
    }

    // ---- The custom body ----

    private fun layout(id: Int) = RemoteViews(context.packageName, id)

    private suspend fun view(block: Block, bytes: Int): RemoteViews = when (block) {
        is Block.Text -> layout(if (block.size == Block.Size.Small) R.layout.openui_notification_text_muted else R.layout.openui_notification_text).apply {
            setTextViewText(R.id.openui_notification_text, spanned(block.text))
            setTextViewTextSize(R.id.openui_notification_text, TypedValue.COMPLEX_UNIT_SP, Metrics.sp(block.size))
            setInt(R.id.openui_notification_text, "setMaxLines", block.maxLines)
            // Before API 28 a TextView has no line height to set; its natural lines are shorter than the budget, never taller.
            if (Build.VERSION.SDK_INT >= 28) setInt(R.id.openui_notification_text, "setLineHeight", (Metrics.lineHeight(block.size) * fontScale * density).toInt())
        }
        is Block.Callout -> layout(R.layout.openui_notification_callout).apply {
            setInt(R.id.openui_notification_callout, "setBackgroundResource", fill(block.tone))
            setTextViewText(R.id.openui_notification_callout_title, block.title)
            setViewVisibility(R.id.openui_notification_callout_title, if (block.title == null) View.GONE else View.VISIBLE)
            setTextViewText(R.id.openui_notification_callout_text, spanned(block.text))
            setInt(R.id.openui_notification_callout_text, "setMaxLines", block.maxLines)
        }
        is Block.Code -> layout(R.layout.openui_notification_code).apply {
            setTextViewText(R.id.openui_notification_code, block.text)
            setInt(R.id.openui_notification_code, "setMaxLines", block.maxLines)
        }
        is Block.Tags -> layout(R.layout.openui_notification_row).apply {
            for (tag in block.tags) addView(R.id.openui_notification_row, layout(R.layout.openui_notification_tag).apply {
                setTextViewText(R.id.openui_notification_tag, tag.text)
                setInt(R.id.openui_notification_tag, "setBackgroundResource", fill(tag.tone))
            })
        }
        is Block.Steps -> layout(R.layout.openui_notification_column).apply {
            block.steps.forEachIndexed { i, step ->
                addView(R.id.openui_notification_body, layout(R.layout.openui_notification_step).apply {
                    setTextViewText(R.id.openui_notification_step_number, "${i + 1}.")
                    setTextViewText(R.id.openui_notification_step_title, step.title)
                    setTextViewText(R.id.openui_notification_step_detail, step.detail)
                    setViewVisibility(R.id.openui_notification_step_detail, if (step.detail == null) View.GONE else View.VISIBLE)
                })
            }
        }
        is Block.Table -> layout(R.layout.openui_notification_column).apply {
            fun row(cells: List<String>, cell: Int) = layout(R.layout.openui_notification_row_tight).apply {
                cells.forEachIndexed { c, text ->
                    addView(R.id.openui_notification_row, layout(cell).apply {
                        setTextViewText(R.id.openui_notification_cell, text)
                        if (block.numeric.getOrNull(c) == true) setInt(R.id.openui_notification_cell, "setGravity", Gravity.END)
                    })
                }
            }
            addView(R.id.openui_notification_body, row(block.header, R.layout.openui_notification_table_head))
            for (cells in block.rows) addView(R.id.openui_notification_body, row(cells, R.layout.openui_notification_table_cell))
        }
        is Block.Image -> {
            val bitmap = bitmap(block.picture, BodyWidthDp, block.heightDp, bytes)
            if (bitmap == null) layout(R.layout.openui_notification_text_muted).apply { setTextViewText(R.id.openui_notification_text, alt(block.picture)) }
            else layout(R.layout.openui_notification_image).apply {
                setImageViewBitmap(R.id.openui_notification_image, bitmap)
                setContentDescription(R.id.openui_notification_image, alt(block.picture))
                // The view may be wider than the lowering assumed; the height it budgeted is the ceiling.
                setInt(R.id.openui_notification_image, "setMaxHeight", (block.heightDp * density).toInt())
            }
        }
        Block.Rule -> layout(R.layout.openui_notification_rule)
        is Block.Columns -> layout(R.layout.openui_notification_row_tight).apply {
            for (cell in block.cells) addView(R.id.openui_notification_row, layout(R.layout.openui_notification_cell).apply {
                for (inner in cell) addView(R.id.openui_notification_body, view(inner, bytes))
            })
        }
        is Block.Field -> layout(R.layout.openui_notification_field).apply {
            setTextViewText(R.id.openui_notification_field_label, block.label)
            setTextViewText(R.id.openui_notification_field_value, block.value)
            setTextViewText(R.id.openui_notification_field_error, block.error)
            setViewVisibility(R.id.openui_notification_field_error, if (block.error == null) View.GONE else View.VISIBLE)
        }
        is Block.Toggle -> layout(R.layout.openui_notification_toggle).apply {
            val mark = when (block.kind) {
                Block.Toggle.Kind.Check -> if (block.on) "☑" else "☐"
                Block.Toggle.Kind.Switch -> if (block.on) "◉" else "○"
            }
            setTextViewText(R.id.openui_notification_toggle_mark, mark)
            setTextViewText(R.id.openui_notification_toggle_label, block.label)
            setTextViewText(R.id.openui_notification_toggle_detail, block.detail)
            setViewVisibility(R.id.openui_notification_toggle_detail, if (block.detail == null) View.GONE else View.VISIBLE)
            setContentDescription(R.id.openui_notification_toggle, "${block.label}, ${if (block.on) "on" else "off"}")
            block.tap?.let { setOnClickPendingIntent(R.id.openui_notification_toggle, pending(bodySlot++, it)) }
        }
        is Block.Stepper -> layout(R.layout.openui_notification_stepper).apply {
            setTextViewText(R.id.openui_notification_stepper_label, "${block.label}: ${block.value}")
            setProgressBar(R.id.openui_notification_stepper_bar, 1000, (block.fraction * 1000).toInt(), false)
            block.down?.let { setOnClickPendingIntent(R.id.openui_notification_stepper_down, pending(bodySlot++, it)) }
            block.up?.let { setOnClickPendingIntent(R.id.openui_notification_stepper_up, pending(bodySlot++, it)) }
        }
        is Block.Taps -> layout(R.layout.openui_notification_row).apply {
            for (tap in block.items) {
                val (cell, label) = when (block.style) {
                    Block.Taps.Style.Buttons -> R.layout.openui_notification_tap_button to tap.label
                    Block.Taps.Style.Disclosure -> R.layout.openui_notification_tap_start to "${if (tap.selected) "▾" else "▸"}  ${tap.label}"
                    Block.Taps.Style.Tabs, Block.Taps.Style.Pager -> (if (tap.selected) R.layout.openui_notification_tap_selected else R.layout.openui_notification_tap) to tap.label
                }
                addView(R.id.openui_notification_row, layout(cell).apply {
                    setTextViewText(R.id.openui_notification_tap, label)
                    tap.gesture?.let { setOnClickPendingIntent(R.id.openui_notification_tap, pending(bodySlot++, it)) }
                })
            }
        }
    }

    private fun fill(tone: Tone): Int = when (tone) {
        Tone.Neutral -> R.drawable.openui_notification_tone_neutral
        Tone.Info -> R.drawable.openui_notification_tone_info
        Tone.Success -> R.drawable.openui_notification_tone_success
        Tone.Warning -> R.drawable.openui_notification_tone_warning
        Tone.Danger -> R.drawable.openui_notification_tone_danger
    }

    private fun spanned(text: RichText): CharSequence {
        if (text.spans.isEmpty()) return text.text
        val out = SpannableString(text.text)
        for (span in text.spans) {
            val what: Any = when (span.style) {
                RichText.Style.Bold -> StyleSpan(Typeface.BOLD)
                RichText.Style.Italic -> StyleSpan(Typeface.ITALIC)
                RichText.Style.Code -> TypefaceSpan("monospace")
                RichText.Style.Underline -> UnderlineSpan()
            }
            out.setSpan(what, span.start.coerceIn(0, out.length), span.end.coerceIn(0, out.length), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }

    // ---- Pictures ----

    private fun alt(picture: Picture): String = when (picture) {
        is Picture.Image -> picture.alt.orEmpty()
        is Picture.Drawn -> picture.alt
    }

    /** The picture as a bitmap of [widthDp] x [heightDp], drawn at the highest scale that stays under [bytes] of ARGB pixels. */
    private suspend fun bitmap(picture: Picture, widthDp: Int, heightDp: Int, bytes: Int, insetDp: Int = 0): Bitmap? {
        val scale = minOf(density, kotlin.math.sqrt(bytes / (4f * widthDp * heightDp)))
        return when (picture) {
            is Picture.Drawn -> {
                val colors = ChartColors(
                    series = if (night) ChartColors.DarkSeries else ChartColors.LightSeries,
                    text = if (night) 0xFFE3E3E3.toInt() else 0xFF1F1F1F.toInt(),
                    muted = if (night) 0xFFC4C7C5.toInt() else 0xFF444746.toInt(),
                    grid = 0x55808080,
                )
                val inset = (insetDp * scale).toInt()
                val width = (widthDp * scale).toInt().coerceAtLeast(2 * inset + 1)
                val height = (heightDp * scale).toInt().coerceAtLeast(1)
                val chart = ChartPainter(width - 2 * inset, height, scale, colors).paint(picture.chart)
                if (inset == 0) chart else Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { Canvas(it).drawBitmap(chart, inset.toFloat(), 0f, null) }
            }
            is Picture.Image -> Images.load(picture.src, (maxOf(widthDp, heightDp) * scale).toInt())?.let { loaded ->
                // The decoder halves, so the result can still be over the share; this brings it under.
                val over = kotlin.math.sqrt(loaded.width.toFloat() * loaded.height * 4 / bytes)
                if (over <= 1f) loaded else Bitmap.createScaledBitmap(loaded, (loaded.width / over).toInt().coerceAtLeast(1), (loaded.height / over).toInt().coerceAtLeast(1), true)
            }
        }
    }

    // ---- PendingIntents ----

    private fun pending(slot: Int, gesture: Gesture): PendingIntent = when (gesture) {
        is Gesture.Dispatch -> broadcast(slot, Wire.of(gesture), mutable = false)
        is Gesture.OpenUrl -> PendingIntent.getActivity(
            context, slot,
            Intent(Intent.ACTION_VIEW, Uri.parse(gesture.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun broadcast(slot: Int, wire: Wire, mutable: Boolean): PendingIntent {
        val intent = Intent(context, OpenUINotificationReceiver::class.java)
            // PendingIntents that differ only in extras are one PendingIntent. The data makes each conversation's
            // and each slot's its own, and the request code is distinct per slot as well.
            .setData(Uri.parse("openui-notification://gesture/${Uri.encode(key)}/$slot"))
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra(KeyExtra, key).putExtra(WireExtra, wire.encode()).putExtra(AnswerExtra, answer)
        val mutability = if (!mutable) PendingIntent.FLAG_IMMUTABLE else if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context, slot, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutability)
    }

    internal companion object {
        const val KeyExtra = "openui.notification.key"
        const val WireExtra = "openui.notification.wire"
        const val AnswerExtra = "openui.notification.answer"
        const val ReplyKey = "openui.notification.reply"
        private const val DismissSlot = 0
        private const val ReplySlot = 1
        private const val FirstActionSlot = 2
        private const val FirstBodySlot = 16

        /** The width a custom body is painted for. Wider than any shade measured, so a picture is scaled down, not up. */
        private const val BodyWidthDp = 320
        /** `BigPictureStyle` keeps 416 x 208 dp of a larger picture (measured). */
        private const val PictureWidthDp = 416
        private const val PictureBytes = 2_000_000
        /** The big picture is cropped to its box: a chart drawn to the bitmap's edge lost the start of its axis labels on API 34. */
        private const val PictureInsetDp = 12
        /**
         * All bitmaps of one custom body share this. The system logs a warning for a custom view over
         * 2,000,000 bytes and drops the view, silently, over 5,000,000 (both measured).
         */
        private const val BodyBytes = 1_800_000
    }
}
