package com.scanwhirl.app.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.scanwhirl.app.R
import com.scanwhirl.app.ScanWhirlApp
import com.scanwhirl.app.store.PictureCapReview
import com.scanwhirl.app.ui.kit.SwHeader
import com.scanwhirl.app.ui.kit.SwPrimaryBar
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.util.SecureView
import com.scanwhirl.app.util.SizeUnits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.text.NumberFormat

/** One doc-bound foreground worksheet. No picker, scratch URI, upload, export or auto-save. */
class PictureCapActivity : BaseActivity() {
    private enum class Scene { LOADING, PICK, CHECKING, REVIEW, INSPECT, SAVING, SAVED, STOPPED }

    private val commitOwner by lazy { ViewModelProvider(this)[PictureCapCommitOwner::class.java] }
    private val repo get() = ScanWhirlApp.from(this).repository
    private lateinit var root: LinearLayout
    private lateinit var content: FrameLayout
    private lateinit var footer: SwPrimaryBar
    private lateinit var header: SwHeader
    private var scene = Scene.LOADING
    private var work: Job? = null
    private var epoch = 0L
    private var catalog: PictureCapReview.Catalog? = null
    private var review: PictureCapReview? = null
    private var first: Int? = null
    private var last: Int? = null
    private var lastEndpoint = false
    private var limitEntry = ""
    private var unit = 1
    private var slot = 1
    private var rendered: Bitmap? = null
    private var possibleSave = false
    private var paper: ImageView? = null
    private var paperStatus: TextView? = null
    private val docId by lazy { intent.getStringExtra(EXTRA_ID).orEmpty() }
    private val revision by lazy { intent.getLongExtra(EXTRA_REVISION, -1L) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // This is uncommitted document content. The lens stays in the same secure window.
        SecureView.apply(window)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SwStyle.color(this@PictureCapActivity, R.color.tok_bg))
            isFocusableInTouchMode = true
        }
        header = SwHeader.build(this, getString(R.string.pc_title), onBack = ::goBack)
        content = FrameLayout(this)
        footer = SwPrimaryBar(this)
        footer.primaryButton.id = R.id.pictureCapPrimary
        root.addView(header, LinearLayout.LayoutParams(-1, -2))
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(footer, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        root.applySystemBarsPadding()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        possibleSave = savedInstanceState?.getBoolean(SAVE_ATTEMPTED) == true
        val status = commitOwner.status.value
        if (status == PictureCapCommitOwner.Status.Idle) {
            if (possibleSave) stopped(R.string.pc_lookup_copy)
            else loadCatalog()
        } else bindCommit(status)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                commitOwner.status.collect { if (it != PictureCapCommitOwner.Status.Idle) bindCommit(it) }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // Only a possible output, never a page, URI, file path or consent to replay.
        if (possibleSave || commitOwner.status.value != PictureCapCommitOwner.Status.Idle) {
            outState.putBoolean(SAVE_ATTEMPTED, true)
        }
        super.onSaveInstanceState(outState)
    }

    private fun loadCatalog(focusLimit: Boolean = false) {
        scene = Scene.LOADING
        notice(R.string.pc_opening)
        val token = restartWork()
        work = lifecycleScope.launch {
            try {
                val loaded = repo.pictureCapCatalog(docId, revision)
                if (!current(token)) {
                    loaded.thumbnails.forEach(Bitmap::recycle)
                    return@launch
                }
                catalog = loaded
                if (loaded.thumbnails.size == 1) {
                    first = 1
                    last = 1
                }
                showPicker(focusLimit)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (current(token)) blocked(failure)
            } catch (_: OutOfMemoryError) {
                if (current(token)) blocked(null)
            }
        }
    }

    private fun showPicker(focusLimit: Boolean = false) {
        val source = catalog ?: return
        scene = Scene.PICK
        val column = panel()
        column.addView(label(source.name, 20f, true), viewParams())
        val range = label("", 17f, true).apply { id = R.id.pictureCapRange }
        range.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        column.addView(range, viewParams(14))
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val firstButton = action("", R.id.pictureCapFirst) {}
        val lastButton = action("", R.id.pictureCapLast) {}
        val endpoints = listOf(firstButton, lastButton)
        endpoints.forEachIndexed { i, button -> controls.addView(button, weighted(i != 0)) }
        column.addView(controls, viewParams(8))
        val scroll = HorizontalScrollView(this).apply {
            id = R.id.pictureCapTray
            isHorizontalScrollBarEnabled = true
        }
        val thumbs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scroll.addView(thumbs)
        column.addView(scroll, viewParams(10))
        val cards = mutableListOf<LinearLayout>()
        val thumbLabels = mutableListOf<TextView>()

        fun update() {
            val start = first
            val end = last
            range.text = when {
                start == null -> getString(R.string.pc_tap_first)
                end == null -> getString(R.string.pc_tap_last)
                else -> getString(R.string.pc_range, number(start), number(end), number(end - start + 1))
            }
            firstButton.text = getString(R.string.pc_first, start?.let(::number) ?: getString(R.string.pc_choose))
            lastButton.text = getString(R.string.pc_last, end?.let(::number) ?: getString(R.string.pc_choose))
            firstButton.isSelected = !lastEndpoint
            lastButton.isSelected = lastEndpoint
            endpoints.forEach { paintAction(it, it.isSelected) }
            cards.forEachIndexed { index, card ->
                val page = index + 1
                val included = start != null && page in start..(end ?: start)
                card.isSelected = included
                card.background = face(included)
                val word = if (included) R.string.pc_page_included else R.string.pc_source_page
                card.contentDescription = getString(word, number(page))
                thumbLabels[index].text = number(page)
                thumbLabels[index].setCompoundDrawablesRelativeWithIntrinsicBounds(
                    if (included) R.drawable.ic_sym_check_circle else 0, 0, 0, 0
                )
            }
        }
        firstButton.setOnClickListener { lastEndpoint = false; update() }
        lastButton.setOnClickListener {
            if (first == null) Toast.makeText(this, R.string.pc_tap_first, Toast.LENGTH_SHORT).show()
            else { lastEndpoint = true; update() }
        }
        source.thumbnails.forEachIndexed { index, bitmap ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isFocusable = true
                setPadding(dp(5), dp(5), dp(5), dp(5))
            }
            val img = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setImageBitmap(bitmap)
            }
            card.addView(img, LinearLayout.LayoutParams(-1, dp(88)))
            val ordinal = label(number(index + 1), 14f, true).apply {
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            card.addView(ordinal, LinearLayout.LayoutParams(-1, -2))
            thumbLabels.add(ordinal)
            card.setOnClickListener {
                val page = index + 1
                val start = first
                when {
                    !lastEndpoint || start == null -> {
                        first = page
                        last = if (source.thumbnails.size == 1) page else null
                        lastEndpoint = true
                    }
                    page < start || page - start >= PictureCapReview.MAX_SELECTED_PAGES -> {
                        Toast.makeText(this, R.string.pc_range_error, Toast.LENGTH_LONG).show()
                    }
                    else -> last = page
                }
                update()
            }
            cards.add(card)
            thumbs.addView(card, LinearLayout.LayoutParams(dp(78), -2).apply { marginEnd = dp(8) })
        }
        update()

        val capLabel = label(getString(R.string.pc_limit), 17f, true)
        capLabel.labelFor = R.id.pictureCapLimit
        column.addView(capLabel, viewParams(20))
        val inputRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val input = EditText(this).apply {
            id = R.id.pictureCapLimit
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            filters = arrayOf(InputFilter.LengthFilter(18))
            minHeight = dp(52)
            hint = getString(R.string.pc_limit_hint)
            setTextColor(SwStyle.color(this@PictureCapActivity, R.color.tok_text))
            setText(limitEntry)
            isSaveEnabled = false
        }
        inputRow.addView(input, weighted(false))
        val unitSpinner = Spinner(this, Spinner.MODE_DROPDOWN).apply {
            id = R.id.pictureCapUnit
            minimumHeight = dp(52)
            contentDescription = getString(R.string.pc_unit)
            adapter = ArrayAdapter(this@PictureCapActivity, android.R.layout.simple_spinner_dropdown_item, units)
            setSelection(unit)
            isSaveEnabled = false
        }
        inputRow.addView(unitSpinner, LinearLayout.LayoutParams(dp(92), dp(52)).apply { marginStart = dp(12) })
        column.addView(inputRow, viewParams(6))
        column.addView(label(getString(R.string.pc_limit_inclusive), 14f), viewParams(8))
        footer.setPrimary(R.string.pc_preview) {
            val start = first
            val end = last
            val value = input.text?.toString().orEmpty()
            val selection = unitSpinner.selectedItemPosition.coerceIn(units.indices)
            val bytes = checkedBytes(value, selection)
            when {
                start == null || end == null -> {
                    Toast.makeText(this, if (start == null) R.string.pc_tap_first else R.string.pc_tap_last,
                        Toast.LENGTH_SHORT).show()
                    firstButton.requestFocus()
                }
                bytes == null -> {
                    input.error = getString(R.string.pc_invalid_limit, number(PictureCapReview.MAX_PDF_BYTES))
                    input.requestFocus()
                }
                else -> {
                    limitEntry = value
                    unit = selection
                    keyboardOff()
                    build(PictureCapReview.Request(start, end, bytes))
                }
            }
        }
        footer.primaryButton.contentDescription = null
        if (focusLimit) input.requestFocus() else root.requestFocus()
    }

    private fun build(request: PictureCapReview.Request) {
        scene = Scene.CHECKING
        removeReview()
        notice(R.string.pc_checking)
        val token = restartWork()
        work = lifecycleScope.launch {
            try {
                val checked = PictureCapReview.prepare(repo, docId, revision, request)
                if (!current(token)) {
                    dispose(checked)
                    return@launch
                }
                review = checked
                slot = 1
                showReview()
                drawSlot()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (current(token)) blocked(failure)
            } catch (_: OutOfMemoryError) {
                if (current(token)) blocked(null)
            }
        }
    }

    private fun showReview() {
        val ours = review ?: return
        scene = Scene.REVIEW
        val column = panel()
        val checked = ours.preview
        val state = if (checked.fits) R.string.pc_within else R.string.pc_over
        column.addView(label(getString(state), 22f, true).apply { id = R.id.pictureCapVerdict }, viewParams())
        column.addView(label(getString(R.string.pc_measured, number(checked.actualBytes),
            number(checked.request.maxBytes)), 16f).apply { id = R.id.pictureCapBytes }, viewParams(6))
        column.addView(label(getString(R.string.pc_unsaved), 14f), viewParams(4))
        addPaper(column, height = dp(276))
        addPager(column)
        column.addView(action(getString(R.string.pc_full), R.id.pictureCapFull) { showLens() }, viewParams(8))
        if (checked.fits) {
            column.addView(action(getString(R.string.pc_change_limit), R.id.pictureCapEdit) { edit(true) },
                viewParams(8))
            footer.setPrimary(R.string.pc_save) { save() }.setActionEnabled(rendered != null)
        } else {
            footer.setPrimary(R.string.pc_change_limit) { edit(true) }
        }
        footer.primaryButton.contentDescription = null
        syncPaper()
    }

    private fun showLens() {
        if (rendered == null || review == null) return
        scene = Scene.INSPECT
        detachPanel()
        val lens = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        content.addView(lens, FrameLayout.LayoutParams(-1, -1))
        addPaper(lens, height = 0, weight = 1f)
        addPager(lens)
        val zoom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        zoom.addView(action(getString(R.string.pc_enlarge), R.id.pictureCapEnlarge) { (paper as? ZoomableImageView)?.magnifyPage() },
            weighted(false))
        zoom.addView(action(getString(R.string.pc_fit_page), R.id.pictureCapFit) { (paper as? ZoomableImageView)?.fitPage() }, weighted(true))
        lens.addView(zoom, viewParams(6))
        footer.setPrimary(R.string.pc_back_preview) { showReview() }
        footer.primaryButton.contentDescription = null
        syncPaper()
    }

    private fun addPaper(column: LinearLayout, height: Int, weight: Float = 0f) {
        val matte = FrameLayout(this).apply {
            background = face(false)
            clipToOutline = true
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        paper = if (scene == Scene.INSPECT) ZoomableImageView(this) else ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        paper?.id = R.id.pictureCapPaper
        matte.addView(paper, FrameLayout.LayoutParams(-1, -1))
        paperStatus = label(getString(R.string.pc_rendering), 16f).apply {
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        matte.addView(paperStatus, FrameLayout.LayoutParams(-1, -1))
        column.addView(matte, LinearLayout.LayoutParams(-1, height, weight).apply { topMargin = dp(12) })
    }

    private fun addPager(column: LinearLayout) {
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val previous = action(getString(R.string.pc_previous), R.id.pictureCapPrevious) { turn(-1) }
        val next = action(getString(R.string.pc_next), R.id.pictureCapNext) { turn(1) }
        controls.addView(previous, weighted(false))
        controls.addView(next, weighted(true))
        column.addView(controls, viewParams(8))
        column.addView(label("", 14f, true).apply {
            id = R.id.pictureCapPosition
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, viewParams(6))
    }

    private fun turn(delta: Int) {
        val pages = review?.preview?.request ?: return
        val count = pages.last - pages.first + 1
        val next = (slot + delta).coerceIn(1, count)
        if (next == slot) return
        slot = next
        drawSlot()
    }

    private fun drawSlot() {
        val ours = review ?: return
        val activeSlot = slot
        rendered = null
        syncPaper()
        val token = restartWork()
        work = lifecycleScope.launch {
            try {
                val bytes = ours.renderPage(activeSlot)
                val bitmap = withContext(Dispatchers.Default) {
                    requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                }
                if (!current(token) || ours !== review || slot != activeSlot) {
                    bitmap.recycle()
                    return@launch
                }
                rendered = bitmap
                syncPaper()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (current(token)) blocked(failure)
            } catch (_: OutOfMemoryError) {
                if (current(token)) blocked(null)
            }
        }
    }

    private fun syncPaper() {
        val request = review?.preview?.request ?: return
        val count = request.last - request.first + 1
        val position = getString(R.string.pc_position, number(slot), number(count), number(request.first + slot - 1))
        findViewById<TextView>(R.id.pictureCapPosition)?.text = position
        findViewById<View>(R.id.pictureCapPrevious)?.isEnabled = slot > 1
        findViewById<View>(R.id.pictureCapNext)?.isEnabled = slot < count
        paper?.setImageBitmap(rendered)
        paper?.contentDescription = if (rendered != null) position else null
        paperStatus?.visibility = if (rendered == null) View.VISIBLE else View.GONE
        listOf(R.id.pictureCapFull, R.id.pictureCapEnlarge, R.id.pictureCapFit).forEach { id ->
            findViewById<View>(id)?.isEnabled = rendered != null
        }
        if (scene == Scene.REVIEW && review?.preview?.fits == true) {
            footer.setActionEnabled(rendered != null)
        }
    }

    private fun edit(focusLimit: Boolean) {
        restartWork()
        removeReview()
        catalog = null
        // Do not reattach yesterday's thumbnails if the document got protected or changed.
        loadCatalog(focusLimit)
    }

    private fun save() {
        val ours = review ?: return
        val source = catalog ?: return
        if (scene != Scene.REVIEW || rendered == null || !ours.preview.fits ||
            commitOwner.status.value != PictureCapCommitOwner.Status.Idle) return
        scene = Scene.SAVING
        possibleSave = true
        restartWork()
        review = null // ownership moves to the retained commit owner
        rendered = null
        catalog = null
        notice(R.string.pc_saving)
        val name = getString(R.string.pc_name, source.name.withoutControl().limitForCopy(56))
        commitOwner.save(ours, name)
    }

    private fun bindCommit(status: PictureCapCommitOwner.Status) {
        when (status) {
            PictureCapCommitOwner.Status.Idle -> Unit
            PictureCapCommitOwner.Status.Saving -> {
                scene = Scene.SAVING
                notice(R.string.pc_saving)
            }
            is PictureCapCommitOwner.Status.Finished -> when (val result = status.result) {
                is PictureCapReview.Save.Saved -> {
                    setResult(RESULT_OK)
                    scene = Scene.SAVED
                    val column = panel()
                    column.addView(label(getString(R.string.pc_saved), 23f, true), viewParams())
                    column.addView(label(result.document.name, 17f, true), viewParams(12))
                    column.addView(label(getString(R.string.pc_saved_bytes, number(result.actualBytes)), 16f),
                        viewParams(6))
                    footer.setPrimary(R.string.pc_open_copy) {
                        startActivity(DocumentViewerActivity.intent(this, result.document.id))
                        finish()
                    }
                    footer.primaryButton.contentDescription = null
                }
                is PictureCapReview.Save.Unconfirmed -> {
                    setResult(RESULT_OK) // Known rename; never discard the original or offer another Save here.
                    stopped(R.string.pc_lookup_copy)
                }
                PictureCapReview.Save.OverLimit -> stopped(R.string.pc_over)
            }
            is PictureCapCommitOwner.Status.Failed -> blockedReason(status.reason)
        }
    }

    private fun blocked(failure: Exception?) = blockedReason((failure as? PictureCapReview.Refused)?.reason)

    private fun blockedReason(reason: PictureCapReview.Rejection?) {
        stopped(when (reason) {
            PictureCapReview.Rejection.SEARCHABLE -> R.string.pc_searchable
            PictureCapReview.Rejection.FINISH_EDITS -> R.string.pc_finish_edits
            PictureCapReview.Rejection.CHANGED_SOURCE -> R.string.pc_changed
            else -> R.string.pc_unavailable
        })
    }

    private fun stopped(message: Int) {
        removeReview()
        catalog = null
        scene = Scene.STOPPED
        notice(message)
        footer.setPrimary(R.string.close) { finish() }
        footer.primaryButton.contentDescription = null
    }

    private fun goBack() {
        when (scene) {
            Scene.INSPECT -> showReview()
            Scene.REVIEW, Scene.CHECKING -> edit(false)
            Scene.SAVING -> Toast.makeText(this, R.string.pc_saving, Toast.LENGTH_SHORT).show()
            else -> finish()
        }
    }

    override fun onStop() {
        super.onStop()
        if (scene != Scene.SAVING && scene != Scene.SAVED) {
            restartWork()
            removeReview()
            if (!isFinishing && !isChangingConfigurations && scene != Scene.STOPPED) {
                stopped(R.string.pc_paused)
            }
        }
    }

    override fun onDestroy() {
        restartWork()
        removeReview()
        catalog = null
        super.onDestroy()
    }

    private fun restartWork(): Long {
        work?.cancel()
        work = null
        epoch += 1
        return epoch
    }

    private fun current(token: Long): Boolean = !isFinishing && !isDestroyed && epoch == token

    private fun removeReview() {
        rendered = null
        paper?.setImageDrawable(null)
        review?.let(::dispose)
        review = null
    }

    private fun detachPanel() {
        paper?.setImageDrawable(null)
        paper = null
        paperStatus = null
        content.removeAllViews()
    }

    private fun notice(message: Int) {
        val column = panel()
        column.addView(label(getString(message), 18f, true), viewParams())
        footer.setPrimary(R.string.close) { goBack() }
        footer.primaryButton.contentDescription = null
        if (scene == Scene.SAVING) footer.setWorking(R.string.pc_saving)
    }

    private fun panel(): LinearLayout {
        detachPanel()
        val scroll = ScrollView(this).apply { isFillViewport = true; isVerticalScrollBarEnabled = true }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(18))
        }
        scroll.addView(column, FrameLayout.LayoutParams(-1, -2))
        content.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        return column
    }

    private fun label(words: CharSequence, size: Float, strong: Boolean = false): TextView = TextView(this).apply {
        text = words
        textSize = size
        setTextColor(SwStyle.color(this@PictureCapActivity, if (strong) R.color.tok_text else R.color.tok_text_2))
        if (strong) typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
    }

    private fun action(text: CharSequence, id: Int, onClick: () -> Unit): TextView = SwStyle.actionLabel(this, 14f).apply {
        this.id = id
        this.text = text
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(8), dp(6), dp(8), dp(6))
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        setOnClickListener { if (isEnabled) onClick() }
        paintAction(this, false)
    }

    private fun paintAction(action: TextView, selected: Boolean) {
        action.background = face(selected)
        action.foreground = SwStyle.pressRipple(this, 10f)
        action.setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(SwStyle.color(this, R.color.tok_text_2), SwStyle.color(this, R.color.tok_text))
        ))
    }

    private fun face(selected: Boolean) = SwStyle.rounded(this, SwStyle.color(this, R.color.tok_surface),
        radiusDp = 12f, stroke = SwStyle.color(this, if (selected) R.color.tok_accent else R.color.tok_line),
        strokeDp = if (selected) 2f else 1f)

    private fun keyboardOff() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
        root.requestFocus()
    }

    private fun number(n: Number): String = NumberFormat.getIntegerInstance(resources.configuration.locales[0]).format(n)
    private fun dp(n: Int) = SwStyle.dp(this, n.toFloat())
    private fun viewParams(gap: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(gap) }
    private fun weighted(second: Boolean) = LinearLayout.LayoutParams(0, -2, 1f).apply {
        if (second) marginStart = dp(8)
    }

    companion object {
        private const val SAVE_ATTEMPTED = "checked_save_attempted"
        private const val EXTRA_ID = "checked_id"
        private const val EXTRA_REVISION = "checked_revision"
        private val units = arrayOf("B", "KB", "MB")
        private val disposeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val numeric = Regex("[0-9]+(?:\\.[0-9]+)?")

        internal fun intent(context: Context, id: String, revision: Long): Intent =
            Intent(context, PictureCapActivity::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_REVISION, revision)

        /** Inclusive, exact integer bytes. Neither Float nor permissive clamping of fractions. */
        internal fun checkedBytes(value: String, selection: Int): Long? {
            val scale = when (selection) {
                0 -> 1L
                1 -> SizeUnits.BYTES_PER_KB
                2 -> SizeUnits.BYTES_PER_MB
                else -> return null
            }
            val clean = value.trim()
            if (clean.length !in 1..18) return null
            val converted = buildString {
                clean.forEach { ch ->
                    val digit = Character.digit(ch, 10)
                    append(if (digit in 0..9) ('0'.code + digit).toChar() else ch)
                }
            }
            if (!numeric.matches(converted)) return null
            return try {
                BigDecimal(converted).multiply(BigDecimal.valueOf(scale)).longValueExact()
                    .takeIf { it in 1..PictureCapReview.MAX_PDF_BYTES }
            } catch (_: ArithmeticException) {
                null
            }
        }

        private fun dispose(review: PictureCapReview) { disposeScope.launch { review.cancel() } }
        private fun String.withoutControl(): String = filterNot { it.isISOControl() }
        private fun String.limitForCopy(n: Int): String = take(n).dropLastWhile { Character.isHighSurrogate(it) }
    }
}
