# openui-notification

An [OpenUI Lang](https://github.com/thesysdev/openui) renderer whose host is the Android notification shade.
A program that arrives in a push becomes a notification. Its buttons are notification actions, its text field
is the inline reply, its choices are reply chips, and the assistant's next answer streams into the same
notification. A whole exchange can be held without opening an app.

Unofficial. Not affiliated with or endorsed by Thesys.

| a push | "Hold it" was tapped | the inline reply | choices | the last answer |
|---|---|---|---|---|
| ![push](docs/shots/02-push.png) | ![thinking](docs/shots/03-thinking.png) | ![typing](docs/shots/05-typing.png) | ![choices](docs/shots/07-choices.png) | ![done](docs/shots/09-done.png) |

Every picture under `docs/shots/` is an `adb exec-out screencap` of an API 34 emulator, cropped to the
notification. `tools/shots.sh` takes all of them. During that run the app's process is killed with `kill -9`
before every tap and every reply.

## Why this is not the Compose renderer, and not the widget renderer

The official Kotlin package draws a Compose tree in your own process. [openui-glance](https://github.com/Shinyaigeek/openui-glance)
draws a home-screen widget: a surface the app owns, about as large as it likes, that scrolls.

A notification is neither.

- The system draws it, from a description the app hands over. There is no view to hold and no callback to pass.
- It is small and it does not scroll. An expanded custom body is 248 dp high on API 34 once it has an action
  row (measured, see below). What does not fit has to be left out.
- It has its own controls, and they are better than anything drawn into it. Three action buttons, one inline
  text reply with the keyboard, a row of reply chips. A text field cannot be drawn in `RemoteViews` at all.
- The app is usually dead when the person taps. A push woke it for a few seconds, an hour ago.

So this renderer is a different shape again.

- The OpenUI runtime (`OpenUISession`) is headless Kotlin, copied from openui-glance. The parser is the
  official `com.openui:openui-lang:1.3.0`.
- A pure function lowers a frame to a `NotificationPlan` under explicit `Limits`. The plan is plain data with
  no Android types: a title, a collapsed line, one body, at most three actions, at most one reply, and a
  record of what was left out. The lowering decides everything. `./gradlew test` checks it on the JVM.
- A thin adapter turns a plan into a `NotificationCompat.Builder`. It decides nothing.
- A tap is data. Each `PendingIntent` carries the conversation's key and the gesture as JSON. The library's
  receiver restores the session from `files/openui-notification/<key>.json`, applies the gesture, saves, and
  posts the notification again.

## Run it

Requirements: JDK 17, Android SDK with platform 37, an emulator or device on API 24 or later. No API key.
Point `ANDROID_HOME` at the SDK, or write `sdk.dir=...` into `local.properties`.

```sh
./gradlew :sample:installDebug
adb shell pm grant dev.shinyaigeek.openui.notification.sample android.permission.POST_NOTIFICATIONS
adb shell am broadcast -n dev.shinyaigeek.openui.notification.sample/.StreamReceiver --es replay brief
```

Pull the shade down. "Hold it" asks for a name with the inline reply, the name leads to three chips, a chip
leads to the last answer. `tools/exchange.sh docs/out` drives the same exchange over adb.

Other replays: `chart`, `steps`, `panel`, `tasks`, `times`. Give each its own conversation with `--es key <name>`.
`--ef speed 2` plays twice as fast. `--ez whole true` shows the program at once, as an app would for a program
that arrived complete in a push. `tools/show.py my.oui` shows a program of your own.

The answers are **scripted, not recorded from a model**. The programs in `sample/replays/*.oui` were written
by hand. `tools/make-replay.py` cuts them into token-sized chunks with seeded pacing (the script and the JSON
Lines format are openui-glance's). The sample's "assistant" is a table from message to script, and it says so
when it gets a message it has no script for.

```sh
./gradlew test    # 124 tests: conformance, lowering, the wire and file formats, the sample's scripts
```

## Use it

The library is a Gradle module, `openui-notification/`. It is not published. Include it from a checkout:

```groovy
// settings.gradle
include ':openui-notification'
project(':openui-notification').projectDir = new File('<checkout>/openui-notification')
```

```kotlin
// app/build.gradle.kts
dependencies { implementation(project(":openui-notification")) }
```

```xml
<!-- AndroidManifest.xml, inside <application>. The library's own manifest adds its receiver. -->
<meta-data android:name="dev.shinyaigeek.openui.notification.host" android:value="com.example.MyHost" />
```

```kotlin
class MyHost : OpenUINotificationHost() {
    override val tools = ToolProvider { name -> myTools[name] }                     // Query / Mutation
    override fun channel(context: Context, key: String) =                           // your channel, your icon
        Presentation("answers", R.drawable.ic_stat, title = "Assistant", freeReply = "Reply")
    override suspend fun onAction(context: Context, key: String, event: ActionEvent) {
        // @ToAssistant: the next user turn. Start the model call in a worker and return.
        if (event.type == ActionEvent.ContinueConversation) enqueueAnswer(context, key, event.humanFriendlyMessage)
    }
}

// A program that arrived whole, for example in an FCM data message:
OpenUINotifications.show(context, key = "thread-42", program = data["program"]!!)

// Tokens as they arrive, in a worker or a service:
val stream = OpenUINotifications.stream(context, "thread-42")
stream.begin()
tokens.collect { stream.append(it) }
stream.finish()
```

The host class needs a no-argument constructor and no state. The library creates it by name in whatever
process a tap lands in. The module ships a consumer R8 rule that keeps it. Without that rule R8 removes the
class, because only the manifest names it. That was checked both ways on the sample's minified release build.

The library never registers a messaging service and creates no channel unless you use `Presentation.default`.
`stream.received()` returns what is already saved, so a restarted worker can resume by prefix.
`OpenUINotifications.cancel(context, key)` removes a notification and forgets its conversation, and a swipe
does the same. `OpenUINotifications.prune(context)` forgets conversations whose notification the system
removed without telling the app (a reboot, an update, a force stop).

### Kotlin versions

`openui-lang` 1.3.0 is Java 8 bytecode with Kotlin 2.4 metadata, and it brings `kotlin-stdlib` 2.4.21. A Kotlin
compiler older than 2.3 refuses to read that. The module passes `-Xskip-metadata-version-check` to its own
compilation when it is built by such a compiler. **The app that includes it needs the same line**, because the
newer standard library is on the app's compile classpath too:

```kotlin
kotlin { compilerOptions { freeCompilerArgs.add("-Xskip-metadata-version-check") } }
```

An app on Kotlin 2.3 or later needs nothing. `tools/consumer-build.sh` proves all three cases. It writes a
throwaway app shaped like a Tauri Android project (AGP and Kotlin on the buildscript classpath,
`android.builtInKotlin=false`, configuration cache on, app on JVM 1.8, compileSdk 37, minSdk 24, R8 on
release, `work-runtime` 2.12.0), includes this module as a subproject and assembles debug and release.

| AGP | Kotlin plugin | Gradle | flag in the app | result |
|---|---|---|---|---|
| 9.3.1 | 2.2.10 | 9.6.1 | yes | BUILD SUCCESSFUL, host class present in the minified APK |
| 9.3.1 | 2.2.10 | 9.6.1 | no | fails: `The actual metadata version is 2.4.0, but the compiler version 2.2.0 can read versions up to 2.3.0` |
| 9.3.1 | 2.3.21 | 9.6.1 | no | BUILD SUCCESSFUL |

In all three the app resolves `androidx.core` 1.13.1 and `kotlin-stdlib` 2.4.21. One more thing found on the
way: `work-runtime` 2.12.0 is built for JVM 11, so its inline Kotlin helpers (`workDataOf`) do not compile
into a JVM 1.8 app. The sample uses `Data.Builder`.

## From a program to a notification

The lowering collects what the components say (a heading, text, a field, buttons, a block) and then decides
where each thing goes.

- **Title.** The first heading (`CardHeader`, or a Markdown document's leading heading). Without one, the
  host's title.
- **Reply.** The first text or choice field that still needs an answer becomes the inline reply. `Input` and
  `TextArea` open the keyboard. `Select` and `RadioGroup` become chips.
- **Actions.** A group of buttons takes action slots only when the whole group fits. Three is all the shade
  shows, and half a choice in the row reads as the whole choice. A group that does not fit is drawn in the
  body as tappable rows. The host's free reply ("Reply", which talks to the assistant) takes a slot only when
  the program left one.
- **Body.** The plainest template that holds the content.

| the content is | body | picture |
|---|---|---|
| only text | `BigTextStyle` | ![text](docs/shots/02-push.png) |
| only text, after an exchange | `MessagingStyle`, last six turns | ![turns](docs/shots/07-choices.png) |
| one `Steps` | `InboxStyle` | ![steps](docs/shots/steps.png) |
| one picture or chart, and up to 100 characters | `BigPictureStyle` | ![chart](docs/shots/chart.png) |
| anything else | `DecoratedCustomViewStyle` with a `RemoteViews` column, fitted by height | ![panel](docs/shots/panel.png) |

A custom body is fitted from the top. What follows the last block that fits is counted, and the header says
so ("3 parts left out"). Nothing is dropped in silence. The tap on the notification itself goes to the
`contentIntent` the host gives, which is where an app shows the rest.

## Interaction

Every tap and reply is one broadcast to `OpenUINotificationReceiver`. Each `PendingIntent` has its own data
URI (`openui-notification://gesture/<key>/<slot>`) and its own request code, because PendingIntents that
differ only in extras are one PendingIntent. The reply's is mutable (the system writes the words into it),
the others are immutable. An intent also carries the number of the answer it was made for. A tap on a
notification that has since shown a newer answer is not applied to the newer answer.

**Text input is native.** This is the one surface where it is.

- A form with one open text field and a submit button collapses into a single reply. The reply action carries
  the submit's label. Sending writes the field and presses the button, with the form's validation.
- A rejected value comes back as a row with the error, and the reply is offered again.

  ![rejected](docs/shots/rejected.png)
- A choice becomes chips. Tapping a chip answers and submits. A choice whose chips do not all fit the one row
  becomes taps in the body instead, which answer and submit the same way.
- **A form with several fields is asked one field at a time**, in program order. A field that already has a
  value or a default is not asked. The answer to the last open field also submits. An answered field shows as
  a line ("Name: Mika"). It cannot be changed from the shade afterwards, because the reply has moved on to
  the next field. A form that needs editing belongs in the app.
- `DatePicker` is left to the app and counted as left out. No picker opens from the shade, and a date typed
  as free text would be stored unchecked.

Checkboxes, switches, slider steps, tabs, accordion rows and pager arrows are views inside the custom body
with their own PendingIntents.

**`@ToAssistant`** is the next user turn. The receiver records what was said, posts the notification in a
"Thinking…" state with nothing left to press, and calls `onAction`. When the host begins the next stream, the
previous answer and the message become history, and a text answer is drawn as a conversation.

**`@OpenUrl`** from a button that does nothing else is an activity `PendingIntent`, so the browser opens
directly. A receiver cannot start an activity: the platform blocks it without an exception (measured on both
API levels). An `@OpenUrl` that is one step among others reaches `onAction`, and the host cannot open it
from there either.

## Conformance

The upstream fixtures (`thesysdev/openui`, `conformance/fixtures/1.0`) are vendored under
`openui-notification/src/test/resources/fixtures`, copied from openui-glance's vendored copy, and run through
this repository's session, not through the parser alone.

| suite | result |
|---|---|
| program fixtures | 58 of 59 pass |
| interaction fixtures | 12 of 12 pass |

The one failure, `actions/011-action-list-is-data`, is in the published parser artifact (1.3.0). The test
records it as a known deviation and asserts that it still fails. The interaction suite encodes and decodes
every interaction as a PendingIntent would carry it, and saves and restores the session before every step.

## Component coverage

All 54 components of the default library (`openuiLibrary`) have a decision. A test fails if one has none.

| component | in a notification |
|---|---|
| `Stack` | A column. A row of two or three plain children is drawn side by side, else one under another. |
| `Card` | Its content. The shade already frames the notification. |
| `CardHeader` | The first one is the title and the collapsed line. Later ones are bold text. |
| `Separator` | A rule, in a custom body. |
| `TextContent`, `Label` | Native text. Sizes and weight are kept in a custom body, not in a system template. |
| `MarkDownRenderer` | Bold, italic, inline code and lists as spans. A leading heading becomes the title. No tables, no images, links are not tappable. |
| `Callout`, `TextCallout` | A toned box. A bound `Callout` shows while its binding is true. It has no timer and no dismiss button. |
| `CodeBlock` | Monospace, wrapped. No colours, no scroll. |
| `Image`, `ImageBlock` | A bitmap fetched and decoded in the app process (http, https, data URI). Alone with a short text it is a `BigPictureStyle`. |
| `ImageGallery` | **Degraded.** The first image. The rest are counted as left out. |
| `Tag`, `TagBlock` | Toned chips on one row. What does not fit becomes "+N". |
| `Steps`, `StepsItem` | Alone, an `InboxStyle` (seven lines, six with actions). Otherwise numbered rows. |
| `Table`, `Col` | **Degraded.** Three columns and six rows at most, fewer if the height runs out. The rest is counted. Cells are text. |
| `Tabs`, `TabItem` | A row of tabs and the open tab's content. A tap switches. |
| `Accordion`, `AccordionItem` | A row per item. A tap opens or closes it. |
| `Carousel` | **Degraded.** One page, with `‹ 1 / 2 ›`. The shade owns the sideways swipe. |
| `Modal` | **Degraded.** While open, its content is part of the body with a close row. A notification has no layer above itself. |
| `Button`, `Buttons` | **Native.** Notification actions when the group fits the row, else tappable rows in the body. Inert while the answer streams. |
| `Form`, `FormControl` | **Native**, one field at a time. See above. |
| `Input`, `TextArea` | **Native.** The inline reply. A password field shows dots. |
| `Select`, `RadioGroup` (+ items) | **Native.** Reply chips when every option fits one row (at most four on API 34). Otherwise taps in the body, as many to a row as fit, so no option is hidden. |
| `CheckBoxGroup`, `SwitchGroup` (+ items) | Rows in a custom body. A tap flips one. The mark is a text glyph, not a real compound button. |
| `Slider` | **Degraded.** `−` and `+` steps and a bar. No drag. A range slider is drawn as its first value. |
| `DatePicker` | **Left out and counted.** Its value is shown if it has one. |
| the nine charts (+ `Series`, `Slice`, `ScatterSeries`, `Point`) | Painted to a bitmap in the app process (the painter is openui-glance's). No hover, no tooltips. Only the bar and line charts were looked at in the shade. |

Not carried over from the web library: hover, tooltips, animation, focus, drag, scrolling of any kind.

## Limits, measured

`sample/src/debug` holds the probes (`BenchReceiver`) and `tools/probe.sh` runs them. The raw output is in
`docs/probes/api34.txt` and `docs/probes/api36.txt`. Both emulators are 1080 x 2400 at 420 dpi. API 36.1 is
the newest image that ran here. There is no API 37 image yet, so compileSdk 37 is compiled against and not
run on.

| what | API 34 | API 36.1 | status | what the library does with it |
|---|---|---|---|---|
| Actions shown, of 5 posted | 3 | 3 | measured | `Actions` cannot be built with a fourth. |
| Reply chips shown, of 6 short ones | 4 | 5 | measured | Chips only when all options fit 4 and the row. Else taps in the body. |
| Chips of a second reply action | none | none | measured | One reply per plan. |
| Tapping a choices-only action's own label | fires with no reply | same | measured | The receiver ignores a reply with no words. |
| Expanded custom view, no actions | 288 dp high, 311 wide | 304 high, 291 wide | measured on 34. On 36 read from uiautomator bounds, not seen | `Limits.heightDp = 288`, `widthDp = 291`. |
| Expanded custom view with an action row | 248 dp | 266 dp | same | 40 dp is taken off the budget. |
| Expanded custom view with reply chips | 280 dp | 308 dp | same | Treated like an action row, which is conservative. |
| Collapsed custom view | 48 dp | not measured | measured on 34 | Not used. Collapsed is always the system's title and one line. |
| `InboxStyle` lines, of 12 | 7, and 6 with actions | same | measured | `Limits.inboxLines`. |
| `BigTextStyle` text height | 221 dp, 201 dp with 3 actions | 201 dp | measured | The text is cut at 10 lines and the cut is counted. |
| `RemoteViews` bitmap bytes | over 2,000,000: logged `RemoteViews too large`. Over 5,000,000: `Removed too large RemoteViews`, and the custom view is gone | same | measured, read from system_server's log | All bitmaps of one body share 1,800,000 bytes. |
| A 4000 x 2000 `BigPictureStyle` bitmap | kept as 1092 x 546 px | same | measured | Painted at 416 x 208 dp, with a 12 dp inset, because the box cropped the axis labels of a chart drawn to the edge (seen once on API 34). |
| One string in the notification's extras | 500,000 characters accepted, 600,000 throws `TransactionTooLargeException` (parcel 1,203,180 bytes) | same | measured | Far above what a plan holds. A 4 KB push is not near it. |
| One string in a `PendingIntent`'s extras | 250,000 delivered. 300,000 is accepted by `notify`, fails on delivery (parcel 602,584 bytes), and stalls the app's broadcast queue | same | measured | A gesture is a few hundred bytes of JSON. |
| Update rate | Above about 5 a second the system drops updates, and the dropped one can be the last. See below | same | measured. The limit of 5.0 is read from the platform's log line | Posts are spaced 300 ms apart, and the last one is read back. |
| `startActivity` from an action's receiver | `Background activity launch blocked`, no exception | same | measured | A link button is an activity `PendingIntent`. |
| Reply history after a re-post without a reply action | not shown | not checked | measured on 34 | The plan carries what was said and the adapter draws it. |

The layouts of the custom body set no line spacing that the lowering does not know about, and the lowering
budgets each block from the same numbers (`plan/Metrics.kt`). Text is wrapped with the platform's own
`StaticLayout` to count lines. A single-line `TextView` came out shorter than its budget on API 34, never
taller.

Not measured: anything on a real device, another manufacturer's shade, a tablet or foldable width, a font
scale other than 1, right-to-left text, API levels below 34.

## Streaming

`stream.append` parses the chunk, saves the session and returns. A single poster makes every `notify` call.
It coalesces: a conversation that asks ten times while one post waits gets one post, of its newest state, and
a state that lowers to the same plan as the one in the shade is not posted again. Updates use
`setOnlyAlertOnce`.

Measured with `tools/count-posts.sh`, which counts the library's posts, the system's "Shedding" log lines, and
reads the sequence number of the notification that is left in the shade:

| run | API 34 | API 36.1 |
|---|---|---|
| `panel`, 177 chunks over 8.2 s, default spacing (300 ms) | 18 posts, 0 shed, shade shows the last | 16 posts, 0 shed, shade shows the last |
| `panel` at 8x (1.0 s) | 7 posts, 0 shed, last shown | 6 posts, 0 shed, last shown |
| `steps`, spacing lowered to 20 ms | 45 posts, shed (`Package enqueue rate is 5.29. Shedding`), last shown | 39 posts, shed (`rate limit (5.0) exceeded`), last shown |

The raw platform, without the library (probe `rate`, 40 updates of one notification):

| gap between updates | API 34: updates found in the shade when read back, and the last one shown | API 36.1 |
|---|---|---|
| 20 ms | 27 of 40, last shown is number 27 | 11 of 40, last shown 39 |
| 100 ms | 24 of 40, last shown 39 | 24 of 40, last shown 40 |
| 210 ms | 35 of 40, last shown 39 | 40 of 40 |
| 250 ms | 40 of 40 | 40 of 40 |
| 400 ms | 40 of 40 | 40 of 40 |

What limits it: `NotificationManagerService` keeps a per-package enqueue rate and sheds above 5 a second. The
number comes from its own log line on both API levels. API 36 logs a second line, `Shedding notify (update)
... rate limit (5.0) exceeded`, under the client-side `NotificationManager` tag. Neither tells the caller. That is why the final frame is read back after it is posted
(`activeNotifications`), and posted again if the shade holds an older one. The read-back was never needed in
the runs above, so the retry path itself is not exercised by any of them.

The spacing is `OpenUINotificationHost.updateIntervalMs`. The allowance is per package, so an app that updates
other notifications at the same time should raise it.

Three more things the emulator showed.

- **The first post of an unrequested answer waits for words.** That post is the one that rings and shows as a
  heads-up. Posted empty, the heads-up had timed out before any text arrived. ![heads-up](docs/shots/heads-up.png)
- **Words before a progress bar.** Collapsed, the platform's progress bar takes the place of the text line. So
  the bar is only used while there is no text. The header says "Writing…" or "Thinking…" either way.
- **Streaming costs about 10 ms a chunk** on the emulator (parse, lower, save, and the worker's start). The
  8.2 s recording took 10 s from the first post to the last.

## Process death

- **Idle kill, then a tap or a reply.** `KILL=1 tools/exchange.sh` kills the process with `kill -9` as root
  before each of four gestures (an action, a text reply, a chip, a switch in a custom body) and checks that
  `pidof` is empty. Every gesture was applied by a new process. It passed on API 34 debug, API 34 minified
  release and API 36.1 debug. The receiver logged 162 to 279 ms from its start to the notification being
  read back in a new process (the minified build was the fastest), and about 165 ms in a live one. 150 ms of
  each is the wait before the read-back. The time the system takes to start the process is not in those
  numbers.
- **Kill in the middle of a stream.** Killed at 190 of 781 characters. JobScheduler restarted the sample's
  worker in a new process within a second, it resumed from the saved prefix and finished at 781. Run once, on
  API 34.
- **A process with no running job gets frozen.** On API 36.1, one minute after boot, the sample's expedited
  job had not been started by JobScheduler, and `ActivityManager` froze the process ten seconds into the
  stream. The notification stayed on "Writing…". The next attempt started the job at once and finished. So
  the model call has to run in something the system counts (a job that has started, a foreground service).
  A coroutine in a broadcast receiver is not enough for a long answer.

## What was verified, and how

Emulators: API 34 `google_apis` x86_64 (screenshots) and API 36.1 `google_apis` x86_64 (uiautomator text and
bounds only, because `screencap` returns an empty file on that image). Headless, driven with adb.

| claim | evidence |
|---|---|
| A program streams into a notification | `docs/shots/01-streaming.png`, `02-push.png`. |
| An action button continues the conversation | `03-thinking.png`, `04-question.png`. The host's log shows the `continue_conversation` event. |
| The inline reply fills the field and submits the form | `05-typing.png`, `06-replied.png`. The event's `formState` held `"$name":"Mika"`, and the next program printed it. |
| Reply chips answer and submit | `07-choices.png`, `08-chosen.png`, `09-done.png`. `formState` held `"$seat":"terrace"`. |
| A switch in a custom body flips | `10-toggled.png`, and the plan read back with `on=true`. |
| A rejected reply shows its error | `rejected.png`. |
| Query, Mutation, and a reply that runs them | `tasks.png`, `tasks-added.png`. |
| Tabs, slider steps, a chart in a body, a chart as a picture | `panel.png`, `panel-week.png`, `chart.png`. The slider's value went 21, 23, 22 on taps. |
| Dark theme | `dark-panel.png`, `dark-chart.png`. |
| Accordion, pager, modal, code, images from a data URI and from https | Shown with `tools/show.py` and looked at on API 34. Not committed. |
| A link button opens the browser | Chrome's first-run activity was resumed after the tap. API 36.1 only. |
| The free reply reaches the host | API 36.1: the unscripted answer quoted the typed words. |
| A swipe forgets the conversation, `prune` forgets the orphans | The files under `files/openui-notification/` were listed before and after. API 36.1. |
| Works after R8 | The exchange above on the sample's minified release build. A relative resource path that R8 broke was found and fixed this way. |

Not verified:

- No real device, no other manufacturer's shade, no lock screen, no Wear or Auto.
- No FCM. A push is stood in for by an adb broadcast. The `show` path is the one an FCM service would call.
- No live model.
- API levels below 34 are compiled for (minSdk 24) and not run. The branches for them (no channels below 26,
  no line height below 28, PendingIntent mutability below 31) are untested.
- TalkBack. Content descriptions are set on toggles and pictures, and nobody listened to them.
- Several conversations streaming at once, notification groups, and the retry after a failed read-back.
- Seven of the nine chart kinds, `ImageGallery`, `TextCallout`, `Tag` colours and side-by-side rows were
  not looked at in the shade. They are covered by lowering tests only.

## Layout

- `openui-notification/` is the library. `runtime/` is the headless session. `plan/` is the pure lowering and
  the `NotificationPlan` model. `internal/` is the Android side: the renderer, the poster, the session files.
- `sample/` is the app with the scripted assistant, and the debug-only probes.
- `tools/` has the replay cutter, the adb drivers used for the checks above, and `consumer-build.sh`.

## Credits and licence

MIT, see `LICENSE`. The runtime (`runtime/`), the chart painter and the replay tooling were copied from
[openui-glance](https://github.com/Shinyaigeek/openui-glance) (MIT, same author) and adapted. The vendored
component spec and conformance fixtures come from `thesysdev/openui` (MIT). Their licence is kept next to
them (`openui-library.spec.LICENSE`, `fixtures/LICENSE`).
