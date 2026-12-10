# ScanWhirl 1.4.0 — shared kit API (wave 1)

Package: `com.scanwhirl.app.ui.kit`. Every signature below is the exact Kotlin in the code on
`redesign/1.4.0-ui`; wave-2 screens code against this file.

All colours come from `SwStyle.color(context, R.color.tok_*)`, all sizes from `SwStyle` constants
(or `R.dimen.sw_*`), and all user-visible words from string resources. Hindi falls back through
`SwType` exactly as before.

---

## New components

### SwBackButton — `SwBackButton.kt`

```kotlin
object SwBackButton {
    fun create(context: Context, onClick: (() -> Unit)? = null): View
}
```

40dp circular outline (`tok_hairline_functional` 1dp, `tok_surface` fill) with a 24dp
`ic_sym_arrow_back` in `tok_text`, inside a 48dp touch box. `contentDescription` is
`R.string.kit_back` ("Back" / "वापस"). The returned view has `id = R.id.swBackButton`.

```kotlin
root.addView(SwBackButton.create(this) { finish() })
```

### SwHeader — `SwHeader.kt`

```kotlin
class SwHeader(context: Context) : LinearLayout(context) {
    data class Action(
        val icon: Int,
        val label: CharSequence,
        val enabled: Boolean,
        val onClick: () -> Unit
    ) {
        constructor(icon: Int, label: CharSequence, onClick: () -> Unit)
    }

    val titleView: TextView
    val subtitleView: TextView
    val actionCount: Int

    fun updateTitle(title: CharSequence): SwHeader
    fun updateSubtitle(subtitle: CharSequence?): SwHeader
    fun setActionEnabled(index: Int, enabled: Boolean): SwHeader

    companion object {
        fun build(
            context: Context,
            title: CharSequence,
            subtitle: CharSequence? = null,
            onBack: (() -> Unit)? = null,
            actions: List<Action> = emptyList()
        ): SwHeader
    }
}
```

60dp minimum height, 16dp rails, title 22sp/800 (2 whole-word lines), subtitle 12sp
`tok_text_3`, actions as 40dp visual pills (48dp touch) with icon + word; a disabled action keeps
its word at 0.4 alpha. `onBack == null` omits the back button.

```kotlin
val header = SwHeader.build(
    this,
    title = document.name,
    subtitle = getString(R.string.stamp_title),
    onBack = { finish() },
    actions = listOf(
        SwHeader.Action(R.drawable.ic_sym_undo, getString(R.string.undo)) { undo() }
    )
)
root.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
header.updateTitle(newName)
header.updateSubtitle(null)
header.setActionEnabled(0, canUndo)
```

### SwDock — `SwDock.kt`

```kotlin
class SwDock(context: Context) : LinearLayout(context) {
    data class Item(
        val icon: Int,
        val label: CharSequence,
        val primary: Boolean = false,
        val danger: Boolean = false,
        val enabled: Boolean = true,
        val pro: Boolean = false,
        val onClick: () -> Unit = {}
    )

    fun setEnabled(index: Int, enabled: Boolean): SwDock

    companion object {
        fun build(context: Context, items: List<Item>): SwDock
    }
}
```

Flat `tok_surface` dock with a 1dp `tok_line` top line, 16dp/8dp padding, items equal weight,
64dp min height, 24dp icon over a 12sp/600 label. `primary` = filled `tok_accent` cell with
`tok_on_accent` ink; `danger` = `tok_danger`; `pro` = the one 18dp Pro badge; disabled = 0.4
alpha, word still readable. Slots have `id = R.id.swDockItem` (icon `swDockIcon`, label
`swDockLabel`, badge `swDockPro`).

```kotlin
val dock = SwDock.build(this, listOf(
    SwDock.Item(R.drawable.ic_sym_edit, getString(R.string.edit)) { edit() },
    SwDock.Item(
        R.drawable.ic_sym_text_fields, getString(R.string.ocr_title), primary = true
    ) { read() },
    SwDock.Item(R.drawable.ic_sym_more_vert, getString(R.string.more)) { more() }
))
root.addView(dock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
dock.setEnabled(1, false)
```

### SwToolStrip — `SwToolStrip.kt`

```kotlin
class SwToolStrip private constructor(context: Context, kind: Kind, fadeColor: Int) : LinearLayout(context) {
    data class ToolItem(
        val icon: Int,
        val label: CharSequence,
        val selected: Boolean = false,
        val enabled: Boolean = true,
        val pro: Boolean = false,
        val onClick: () -> Unit = {}
    )

    data class ChipItem(
        val icon: Int?,
        val label: CharSequence,
        val selected: Boolean = false,
        val primary: Boolean = false,
        val enabled: Boolean = true,
        val pro: Boolean = false,
        val onClick: () -> Unit = {}
    )

    fun updateTools(items: List<ToolItem>): SwToolStrip
    fun updateChips(items: List<ChipItem>): SwToolStrip
    fun update(items: List<*>): SwToolStrip
    fun refresh(): SwToolStrip

    companion object {
        fun tools(
            context: Context,
            items: List<ToolItem>,
            fadeColor: Int = SwStyle.color(context, R.color.tok_surface)
        ): SwToolStrip

        fun chips(
            context: Context,
            items: List<ChipItem>,
            fadeColor: Int = SwStyle.color(context, R.color.tok_surface)
        ): SwToolStrip
    }
}
```

Tool variant: 72dp cells, 48x28dp plate (selected = `tok_accent_soft` plate + accent ink),
12sp/600 label, optional 18dp Pro badge. Chip variant: 44dp visual chips (12dp radius, 1dp
`tok_hairline_functional`, `tok_surface_2` -> `tok_surface` gradient, 20dp icon + 14sp/700 word;
`primary` filled accent, `selected` accent-soft + accent boundary). Both: no native scrollbar,
2dp indicator (track `tok_line`, thumb `tok_hairline_functional`), 32dp right-edge fade only
while more content is off-screen. `update(items: List<*>)` dispatches to the typed rebind for
the strip's own variant; `updateTools` / `updateChips` stay type-safe.

The strip has no horizontal padding of its own: place it inside the screen's 16dp rail so the
first cell lines up with the header and the fade sits at the content edge.

```kotlin
val strip = SwToolStrip.tools(this, listOf(
    SwToolStrip.ToolItem(R.drawable.ic_sym_rotate_right, getString(R.string.rotate_right), selected = true) { rotate() },
    SwToolStrip.ToolItem(R.drawable.ic_sym_aspect_ratio, getString(R.string.edit)) { crop() }
))
root.addView(strip, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

strip.updateTools(listOf(
    SwToolStrip.ToolItem(R.drawable.ic_sym_aspect_ratio, getString(R.string.edit)) { crop() }
))

val actions = SwToolStrip.chips(this, listOf(
    SwToolStrip.ChipItem(R.drawable.ic_sym_share, getString(R.string.share_pdf)) { share() },
    SwToolStrip.ChipItem(R.drawable.ic_sym_description, getString(R.string.edit), pro = true) { word() }
))
```

### SwNameField — `SwNameField.kt`

```kotlin
class SwNameField(context: Context) : LinearLayout(context) {
    val labelView: TextView
    val input: EditText
    val suffixView: TextView
    val hintView: TextView

    fun getName(): String
    fun finalName(): String
    fun error(): String?
    fun showMessage(text: CharSequence?, warning: Boolean = true): SwNameField

    companion object {
        fun create(
            context: Context,
            initial: CharSequence,
            suffix: CharSequence?,
            existingNames: () -> Set<String>,
            exceptName: String? = null,
            onChange: ((String) -> Unit)? = null
        ): SwNameField
    }
}
```

"File name" label + 52dp field (12dp radius) + fixed read-only extension suffix + one inline
line. Invalid characters `\ / : * ? " < > |` show `R.string.kit_name_invalid`; a Library
collision shows `R.string.kit_name_collision` with the exact fallback name. `finalName()` uses
`OutputNames.uniqueName` (the existing " (2)", " (3)" dedupe) and excludes `exceptName` from the
collision set. `existingNames` is read lazily on every edit/query. `error()` is the visible
message or null. Ids: `swNameField`, `swNameLabel`, `swNameInput`, `swNameSuffix`, `swNameHint`.

```kotlin
val name = SwNameField.create(
    this,
    initial = "Rent agreement - compressed",
    suffix = ".pdf",
    existingNames = { repository.allNames() },
    exceptName = null,
    onChange = { applyRunEnabled() }
)
root.addView(name)
val safe = name.finalName()     // e.g. "Rent agreement - compressed (2)"
val message = name.error()
```

### SwDragReorder — `SwDragReorder.kt`

```kotlin
object SwDragReorder {
    interface Controller {
        var isEnabled: Boolean
        fun startDragAt(index: Int): Boolean
        fun detach()
    }

    fun attach(
        recyclerView: RecyclerView,
        handleViewId: Int,
        onMoved: (from: Int, to: Int) -> Unit,
        onDropped: () -> Unit = {}
    ): Controller

    fun <T> attach(
        recyclerView: RecyclerView,
        handleViewId: Int,
        items: MutableList<T>,
        onDropped: () -> Unit = {}
    ): Controller
}
```

`ItemTouchHelper` wrapper. A drag starts only from a touch on the handle view
(`id == handleViewId`) inside the item; long-press elsewhere does not reorder, so tap-to-select
still works. Handles are installed automatically when an item view attaches (`onChildViewAttached`
+ existing children on attach).

With the `onMoved` overload the caller MUST move the item in the adapter's backing list and call
`notifyItemMoved(from, to)` inside `onMoved`, because ItemTouchHelper's live reflow depends on the
adapter agreeing. With the `MutableList` overload the helper performs
`items.add(to, items.removeAt(from))` and `adapter.notifyItemMoved(from, to)` itself.

How a page-grid adapter uses it (`ui/pagegrid/PageGridView` or its wave-2 replacement):

```kotlin
private lateinit var reorder: SwDragReorder.Controller

fun attachReorder(grid: RecyclerView, adapter: PageGridAdapter) {
    reorder = SwDragReorder.attach(
        recyclerView = grid,
        handleViewId = R.id.pageDragHandle,     // the handle wave 2 adds to item_page_grid.xml
        items = adapter.pages,                  // MutableList<File> read by the adapter
        onDropped = { onOrderChanged(adapter.pages.toList()) }
    )
}

fun moveTo(from: Int, to: Int) = reorder.startDragAt(from) // TalkBack/keyboard "move"
override fun onDestroy() { reorder.detach() }
```

No `notifyItemMoved` is needed on the screen side with the list overload; the helper does it.

---

## Changed kit surface (same names, new spec geometry)

### SwStyle — `SwStyle.kt`

```kotlin
object SwStyle {
    const val RAIL_DP = 16f
    const val PRIMARY_HEIGHT_DP = 56f
    const val PRIMARY_RADIUS_DP = 16f
    const val HEADER_HEIGHT_DP = 60f
    const val DOCK_HEIGHT_DP = 64f
    const val BACK_BUTTON_DP = 40f
    const val STRIP_CELL_DP = 72f
    const val STRIP_PLATE_WIDTH_DP = 48f
    const val STRIP_PLATE_HEIGHT_DP = 28f
    const val STRIP_FADE_DP = 32f
    const val STRIP_INDICATOR_DP = 2f
    const val PRO_BADGE_HEIGHT_DP = 18f

    // existing: RADIUS_CARD_DP = 16f, RADIUS_CONTROL_DP = 12f, RADIUS_SHEET_DP = 24f,
    //           TOUCH_MIN_DP = 48f, SPACE_1_DP..SPACE_6_DP

    fun proBadge(
        context: Context,
        text: CharSequence = context.getString(R.string.badge_pro)
    ): TextView
}
```

`SwStyle.card()` is unchanged in signature and now is the one card paint the spec names:
`tok_surface_2` -> `tok_surface`, 16dp radius, 1dp `tok_hairline_functional`.

```kotlin
val badge = SwStyle.proBadge(this)         // 18dp tall, 12sp/700, tok_pro on tok_pro_soft
root.addView(badge, LinearLayout.LayoutParams(WRAP_CONTENT, SwStyle.dp(this, SwStyle.PRO_BADGE_HEIGHT_DP)))
```

### SwType — `SwType.kt`

```kotlin
object SwType {
    const val CAPTION_MIN_SP = 12f   // new alias: the absolute floor, equal to CAPTION_SP
}
```

### SwPrimaryBar — `SwPrimaryBar.kt`

Public API unchanged. The commit is now built from `SwStyle.PRIMARY_HEIGHT_DP` (56dp) and
`SwStyle.PRIMARY_RADIUS_DP` (16dp) instead of literals.

### DocCard — `DocCard.kt`

Public API unchanged: `DocCard(context)`, `bind(document, meta, onShare, onMore, search = null)`,
`setSelection(active, checked)`, `asCompact()`.

Visual changes: standard `SwStyle.card()` (16dp radius + functional hairline), thumb 56x75dp,
name 16sp/700 up to 2 whole-word lines, meta 13sp (14sp in Hindi), ONE laid-out 48dp `⋮`
(`moreButton`). `shareButton` remains a public, functional view (hosts/tests may still click it)
but it is no longer added to the row; Share lives in the card's sheet.

### ToolTile — `ToolTile.kt`

Public API unchanged. `proTag` is now the one Pro badge (18dp minimum height, 12sp/700,
`tok_pro` on `tok_pro_soft`); `asHubTile()` keeps its exact 18dp placement.

### SwChip — `SwChip.kt`

`withProTag(): SwChip` unchanged; it now appends `SwStyle.proBadge(context)` (18dp, 12sp/700,
`tok_pro`) instead of a bespoke gold pill.

### Resources added (prefix `kit_`)

- `values/strings_kit.xml` and `values-hi/strings_kit.xml`: `kit_back`, `kit_file_name`,
  `kit_name_collision`, `kit_name_invalid`, `kit_drag_handle`.
- `values/ids_kit.xml`: `swBackButton`, `swHeader*`, `swDock*`, `swStrip*`, `swName*`.
- `values/dimens_tokens.xml`: `sw_rail`, `sw_header_height`, `sw_dock_height`,
  `sw_back_button`, `sw_strip_*`, `sw_pro_badge_h`, `sw_text_caption_min`.

### App theme font

`Base.Theme.ScanWhirl` now sets `android:fontFamily`/`fontFamily = @font/manrope` and points all
fifteen `textAppearance*` roles at `TextAppearance.ScanWhirl.M3.*` (same M3 size/weight, Manrope
family). XML TextViews, Buttons and EditTexts therefore render Manrope; `SwType` still resolves
Hindi through the platform Devanagari fallback. `Theme.ScanWhirl.Serif` / `.Mono` still override
the family for the user's font choice.
