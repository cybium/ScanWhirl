package com.scanwhirl.app.submissionproof

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.method.DigitsKeyListener
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.scanwhirl.app.BuildConfig
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.BaseActivity
import com.scanwhirl.app.ui.applySystemBarsPadding
import com.scanwhirl.app.ui.kit.SwHeader
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwType
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** A private synthetic proof. Debug/test only; no Library picker and no output handoff. */
class SubmissionPacketProofActivity : BaseActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val generation = AtomicInteger()
    private val renderGeneration = AtomicInteger()
    @Volatile private var destroyed = false
    @Volatile private var workspace: PacketProofWorkspace? = null
    private val disposed = CountDownLatch(1)
    @Volatile private var workspaceRemoved = false

    private val order = mutableListOf<PacketPage>()
    private val choices = PacketFixture.entries.flatMap { source ->
        (0..1).map { PacketPage(source, it) }
    }
    private var activePage: PacketPage? = null
    private data class FolioFrame(val page: PacketPage, val output: PacketPreview?)
    private var displayedFrame: FolioFrame? = null
    private val slots = mutableListOf<Button>()
    private lateinit var scroll: ScrollView
    private lateinit var selected: LinearLayout
    private lateinit var choose: Button
    private lateinit var moveAction: Button
    private lateinit var replaceAction: Button
    private lateinit var empty: TextView
    private lateinit var limit: EditText
    private lateinit var status: TextView
    private lateinit var build: Button
    private lateinit var cancel: Button
    private lateinit var previewPanel: LinearLayout
    private lateinit var preview: ImageView
    private lateinit var previewPosition: TextView
    private lateinit var receipt: TextView
    private lateinit var sourceLine: TextView
    private var proof: PacketPreview? = null
    private var displayedImage: Bitmap? = null
    private var ready = false
    private var building = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.TEST_BUILD) {
            finish()
            return
        }

        val root = column().apply {
            setBackgroundColor(SwStyle.color(this@SubmissionPacketProofActivity, R.color.tok_bg))
        }
        val header = SwHeader.build(this, title = getString(R.string.packet_proof_title),
            onBack = { finish() })
        root.addView(header, fullRow())

        scroll = ScrollView(this).apply { isFillViewport = true }
        val form = column().apply { setPadding(dp(20), 0, dp(20), dp(16)) }
        scroll.addView(form, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        form.addView(label(R.string.packet_folio_disclaimer))
        choose = button(R.string.packet_folio_choose) { choosePages() }.apply {
            id = R.id.packetFolioChoose
        }
        form.addView(choose, fullRow())
        empty = label(R.string.packet_proof_no_pages)
        form.addView(empty, fullRow())

        previewPanel = column().apply { isVisible = false }
        previewPosition = heading(R.string.packet_proof_order).apply {
            id = R.id.packetFolioPosition
            ViewCompat.setAccessibilityHeading(this, true)
        }
        previewPanel.addView(previewPosition, fullRow())
        sourceLine = label(R.string.packet_proof_preview).apply { id = R.id.packetFolioSource }
        previewPanel.addView(sourceLine, fullRow())

        val pageHeight = minOf(380, (resources.configuration.screenHeightDp * 0.40f).toInt(),
            (resources.configuration.screenWidthDp * 0.96f).toInt()).coerceAtLeast(176)
        preview = ImageView(this).apply {
            id = R.id.packetFolioPaper
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(SwStyle.color(this@SubmissionPacketProofActivity, R.color.tok_canvas))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        previewPanel.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            dp(pageHeight)).apply { topMargin = dp(8) })

        selected = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        repeat(4) { index ->
            val slot = Button(this).apply {
                id = SLOT_IDS[index]
                isAllCaps = false
                minWidth = dp(48)
                minimumWidth = dp(48)
                minHeight = dp(48)
                minimumHeight = dp(48)
                foreground = SwStyle.pressRipple(this@SubmissionPacketProofActivity, 8f)
                setOnFocusChangeListener { control, focused ->
                    control.foreground = if (focused)
                        SwStyle.focusOutline(this@SubmissionPacketProofActivity, 8f)
                    else SwStyle.pressRipple(this@SubmissionPacketProofActivity, 8f)
                }
                setOnClickListener {
                    val selectedPage = order.getOrNull(index) ?: return@setOnClickListener
                    activePage = selectedPage
                    renderOrder()
                }
            }
            slots.add(slot)
            selected.addView(slot, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT,
                1f).apply { marginStart = if (index == 0) 0 else dp(4) })
        }
        previewPanel.addView(selected, fullRow())
        moveAction = button(R.string.packet_proof_move) {
            chooseMove(activePage?.let(order::indexOf) ?: -1)
        }.apply { id = R.id.packetFolioMove }
        replaceAction = button(R.string.packet_proof_replace) {
            chooseReplacement(activePage?.let(order::indexOf) ?: -1)
        }.apply { id = R.id.packetFolioReplace }
        previewPanel.addView(twoButtons(moveAction, replaceAction))
        receipt = label(R.string.packet_proof_receipt).apply {
            id = R.id.packetFolioReceipt
            isVisible = false
        }
        previewPanel.addView(receipt, fullRow())
        form.addView(previewPanel, fullRow())

        form.addView(heading(R.string.packet_proof_limit))
        limit = EditText(this).apply {
            id = R.id.packetFolioLimit
            isSaveEnabled = false // restored together with the fictional selection, never an old proof
            keyListener = DigitsKeyListener.getInstance("0123456789\u0966\u0967\u0968\u0969\u096A\u096B\u096C\u096D\u096E\u096F")
            setRawInputType(InputType.TYPE_CLASS_NUMBER)
            isSingleLine = true
            minHeight = dp(48)
            hint = getString(R.string.packet_proof_limit_hint)
            contentDescription = getString(R.string.packet_proof_limit)
        }
        form.addView(limit, fullRow())
        restoreDraft(savedInstanceState)
        limit.doAfterTextChanged {
            limit.error = null
            invalidateProof()
            renderOrder()
        }

        val dock = column().apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(SwStyle.color(this@SubmissionPacketProofActivity, R.color.tok_surface))
        }
        status = label(R.string.packet_proof_preparing).apply {
            id = R.id.packetFolioStatus
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        dock.addView(status, fullRow())
        build = button(R.string.packet_proof_build) {
            if (proof != null) scroll.scrollTo(0, previewPanel.top) else buildPreview()
        }.apply {
            id = R.id.packetFolioBuild
            isEnabled = false
        }
        cancel = button(android.R.string.cancel) { cancelPreview() }.apply { isVisible = false }
        dock.addView(twoButtons(build, cancel))
        root.addView(dock, fullRow())
        setContentView(root)
        root.applySystemBarsPadding()
        renderOrder()

        worker.execute {
            if (destroyed) return@execute
            try {
                val created = PacketProofWorkspace(applicationContext)
                workspace = created
                created.prepare()
                publish {
                    ready = true
                    status.setText(if (order.map { it.fixture }.toSet().size == 2)
                        R.string.packet_proof_not_checked else R.string.packet_proof_choose_both)
                    renderOrder()
                }
            } catch (_: Exception) {
                publish { status.setText(R.string.packet_proof_failed) }
            } catch (_: OutOfMemoryError) {
                publish { status.setText(R.string.packet_proof_failed) }
            }
        }
    }

    private fun restoreDraft(state: Bundle?) {
        val given = state ?: return
        val selected = given.getIntArray(STATE_ORDER) ?: return
        if (selected.size > choices.size || selected.distinct().size != selected.size ||
            selected.any { it !in choices.indices }) return
        order.addAll(selected.map { choices[it] })
        activePage = choices.getOrNull(given.getInt(STATE_ACTIVE, -1))?.takeIf { it in order }
        given.getString(STATE_LIMIT)?.takeIf { it.length <= 8 }?.let { limit.setText(it) }
        // The new workspace will re-render its sealed fixture. Prior generated output is not restored.
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::limit.isInitialized) return
        outState.putIntArray(STATE_ORDER, order.map(choices::indexOf).toIntArray())
        outState.putInt(STATE_ACTIVE, activePage?.let(choices::indexOf) ?: -1)
        outState.putString(STATE_LIMIT, limit.text.toString().takeIf { it.length <= 8 })
    }

    private fun renderOrder() {
        val page = activePage?.takeIf { it in order } ?: order.firstOrNull()
        activePage = page
        empty.isVisible = ready && page == null
        previewPanel.isVisible = page != null
        slots.forEachIndexed { index, slot ->
            val represented = order.getOrNull(index)
            slot.isVisible = represented != null
            slot.isEnabled = represented != null && !building
            if (represented != null) {
                slot.text = getString(R.string.packet_folio_number, index + 1)
                slot.contentDescription = getString(R.string.packet_folio_index,
                    index + 1, order.size, pageLabel(represented))
                slot.isSelected = represented == page
                slot.setTextColor(SwStyle.color(this,
                    if (slot.isSelected) R.color.tok_accent else R.color.tok_text))
                slot.background = SwStyle.rounded(this,
                    SwStyle.color(this, R.color.tok_surface), 8f,
                    SwStyle.color(this, if (slot.isSelected) R.color.tok_accent
                        else R.color.tok_hairline_functional))
                ViewCompat.setStateDescription(slot, if (slot.isSelected)
                    getString(R.string.packet_folio_selected) else null)
            }
        }
        if (page != null) {
            previewPosition.animate().cancel()
            previewPosition.translationX = 0f
            val index = order.indexOf(page)
            previewPosition.text = getString(if (proof == null) R.string.packet_folio_draft_page
                else R.string.packet_folio_output_page, index + 1, order.size)
            sourceLine.text = getString(R.string.packet_folio_source, pageLabel(page))
            moveAction.contentDescription = getString(R.string.packet_proof_move_page, pageLabel(page))
            replaceAction.contentDescription = getString(R.string.packet_proof_replace_page, pageLabel(page))
            renderPage(page, index)
        } else {
            renderGeneration.incrementAndGet()
            displayedFrame = null
            replacePreviewBitmap(null)
        }
        updateControls()
    }

    private fun choosePages() {
        if (!ready || building) return
        val previous = order.toList()
        val draft = previous.toMutableList()
        val options = column()
        choices.forEach { page ->
            options.addView(CheckBox(this).apply {
                text = pageLabel(page)
                isChecked = page in draft
                minHeight = dp(48)
                setOnCheckedChangeListener { _, checked ->
                    if (checked && page !in draft) draft.add(page)
                    else if (!checked) draft.remove(page)
                }
            }, fullRow())
        }
        SwSheet.builder(this)
            .setTitle(R.string.packet_folio_choose)
            .setContent(options)
            .setPrimary(R.string.packet_folio_use_pages) {
                if (order == draft) return@setPrimary
                val before = activePage
                val slot = (before?.let(previous::indexOf) ?: 0).coerceAtLeast(0)
                order.clear()
                order.addAll(draft)
                activePage = before?.takeIf { it in order }
                    ?: order.getOrNull(slot.coerceAtMost(order.lastIndex))
                invalidateProof()
                renderOrder()
            }
            .setSecondary(android.R.string.cancel)
            .build().setOnDismissListener { choose.requestFocus() }.show()
    }

    private fun chooseMove(index: Int) {
        if (building || index !in order.indices) return
        val destinations = listOf(index - 1, index + 1).filter { it in order.indices }
        SwSheet.builder(this)
            .setTitle(R.string.packet_proof_move)
            .setOptions(destinations.map {
                getString(if (it < index) R.string.packet_proof_earlier else R.string.packet_proof_later)
            }) { which, _ -> move(index, destinations[which]) }
            .setSecondary(android.R.string.cancel)
            .build().show()
    }

    private fun chooseReplacement(index: Int) {
        if (building || index !in order.indices) return
        val available = choices.filter { it !in order }
        if (available.isEmpty()) return
        SwSheet.builder(this)
            .setTitle(R.string.packet_proof_replace)
            .setOptions(available.map(::pageLabel)) { which, _ ->
                replace(index, available[which])
            }
            .setSecondary(android.R.string.cancel)
            .build().show()
    }

    private fun replace(index: Int, next: PacketPage) {
        if (building || index !in order.indices || next in order) return
        val newOrder = PacketProofWorkspace.replaceSlot(order, index, next)
        order.clear()
        order.addAll(newOrder)
        activePage = next
        invalidateProof()
        renderOrder()
    }

    private fun move(from: Int, to: Int) {
        if (building || from !in order.indices || to !in order.indices) return
        order.add(to, order.removeAt(from))
        invalidateProof()
        renderOrder()
        if (motionAllowed()) {
            // The page and targets are stationary. Only the new position caption settles into place.
            val rtl = previewPosition.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val relative = if ((to > from) != rtl) -1 else 1
            previewPosition.translationX = (dp(6) * relative).toFloat()
            previewPosition.animate().translationX(0f).setDuration(130L).start()
        }
    }

    private fun updateControls() {
        val canChoose = ready && !building
        choose.isEnabled = canChoose
        moveAction.isEnabled = canChoose && order.size > 1
        replaceAction.isEnabled = canChoose && order.isNotEmpty() && order.size < choices.size
        limit.isEnabled = canChoose
        build.isEnabled = canChoose && order.map { it.fixture }.toSet().size == 2
        build.setText(if (proof != null) R.string.packet_proof_view_output else R.string.packet_proof_build)
        cancel.isVisible = building
    }

    private fun buildPreview() {
        if (!ready || building) return
        val maximum = PacketSizeRule.parse(limit.text.toString())
        if (maximum == null) {
            limit.error = getString(R.string.packet_proof_bad_limit)
            limit.requestFocus()
            return
        }
        val session = workspace ?: return
        invalidateProof()
        val ticket = generation.incrementAndGet()
        val pages = order.toList()
        building = true
        status.setText(R.string.packet_proof_building)
        renderOrder()
        worker.execute {
            if (destroyed || ticket != generation.get()) return@execute
            try {
                session.clearCancellation()
                if (ticket != generation.get()) return@execute
                val checked = session.build(pages, maximum)
                if (destroyed || ticket != generation.get()) {
                    session.dropPreview()
                    return@execute
                }
                publish {
                    if (ticket == generation.get()) {
                        building = false
                        proof = checked
                        val headline = getString(if (checked.fitsLimit) R.string.packet_proof_fits
                            else R.string.packet_proof_miss)
                        status.text = "$headline\n" +
                            getString(R.string.packet_proof_sizes, checked.bytes, checked.limit)
                        receipt.text = getString(R.string.packet_proof_receipt) + "\n" +
                            checked.pages.mapIndexed { i, page ->
                                getString(R.string.packet_proof_slot, i + 1, pageLabel(page))
                            }.joinToString("\n")
                        receipt.isVisible = false
                        renderOrder()
                        scroll.post { if (proof === checked) scroll.scrollTo(0, previewPanel.top) }
                    }
                }
            } catch (_: CancellationException) {
                publish { showFailure(ticket, R.string.packet_proof_cancelled) }
            } catch (_: PacketProofWorkspace.StaleFixture) {
                publish { showFailure(ticket, R.string.packet_proof_stale) }
            } catch (_: Exception) {
                publish { showFailure(ticket, R.string.packet_proof_failed) }
            } catch (_: OutOfMemoryError) {
                publish { showFailure(ticket, R.string.packet_proof_failed) }
            }
        }
    }

    private fun showFailure(ticket: Int, message: Int) {
        if (ticket != generation.get()) return
        building = false
        invalidateProof()
        status.setText(message)
        renderOrder()
    }

    private fun renderPage(page: PacketPage, index: Int) {
        val checked = proof
        val frame = FolioFrame(page, checked)
        val session = workspace ?: return
        if (!ready || building || displayedFrame == frame) return
        val ticket = generation.get()
        val rendering = renderGeneration.incrementAndGet()
        displayedFrame = frame
        replacePreviewBitmap(null)
        worker.execute {
            if (destroyed || ticket != generation.get() || rendering != renderGeneration.get()) return@execute
            try {
                // A cancelled build and its cleanup are serialized ahead of this fresh input read.
                val bitmap = if (checked == null) {
                    session.clearCancellation()
                    session.renderSource(page)
                } else session.render(checked, index)
                runOnUiThread {
                    if (!destroyed && displayedFrame == frame && ticket == generation.get() &&
                        rendering == renderGeneration.get()) {
                        replacePreviewBitmap(bitmap)
                        preview.contentDescription = pageLabel(page)
                        if (checked != null && !receipt.isVisible) {
                            receipt.isVisible = true
                            revealPaper()
                        }
                    } else bitmap.recycle()
                }
            } catch (_: CancellationException) {
                // Returning to the latest state is driven by the button/state change, not a delay.
            } catch (_: PacketProofWorkspace.StaleFixture) {
                publish { showRenderFailure(frame, ticket, rendering, R.string.packet_proof_stale) }
            } catch (_: Exception) {
                publish { showRenderFailure(frame, ticket, rendering, R.string.packet_proof_failed) }
            } catch (_: OutOfMemoryError) {
                publish { showRenderFailure(frame, ticket, rendering, R.string.packet_proof_failed) }
            }
        }
    }

    private fun showRenderFailure(frame: FolioFrame, ticket: Int, rendering: Int, message: Int) {
        if (displayedFrame != frame || ticket != generation.get() ||
            rendering != renderGeneration.get()) return
        if (frame.output != null) showFailure(ticket, message)
        else {
            status.setText(message)
            replacePreviewBitmap(null)
        }
    }

    private fun motionAllowed(): Boolean =
        Build.VERSION.SDK_INT >= 26 && ValueAnimator.areAnimatorsEnabled() &&
            getSystemService(ActivityManager::class.java)?.isLowRamDevice == false

    private fun revealPaper() {
        if (!motionAllowed()) return
        // Only paper pixels fade in. State, hit targets and focus already exist.
        preview.alpha = 0.70f
        preview.animate().alpha(1f).setDuration(140L).start()
    }

    private fun cancelPreview() {
        workspace?.cancelBuild()
        building = false
        invalidateProof()
        status.setText(R.string.packet_proof_cancelled)
        renderOrder()
    }

    private fun invalidateProof() {
        generation.incrementAndGet()
        if (proof != null || displayedFrame?.output != null) {
            displayedFrame = null
            replacePreviewBitmap(null)
        } else if (displayedImage == null) {
            // An invalidated queued input render may not publish, so allow the current one to restart.
            displayedFrame = null
        }
        proof = null
        receipt.isVisible = false
        workspace?.let { owner -> worker.execute { owner.dropPreview() } }
        if (ready && !building) status.setText(R.string.packet_proof_not_checked)
    }

    private fun replacePreviewBitmap(bitmap: Bitmap?) {
        preview.animate().cancel()
        preview.alpha = 1f
        preview.setImageBitmap(bitmap)
        preview.importantForAccessibility = if (bitmap == null) View.IMPORTANT_FOR_ACCESSIBILITY_NO
            else View.IMPORTANT_FOR_ACCESSIBILITY_YES
        displayedImage?.recycle()
        displayedImage = bitmap
    }

    private fun publish(action: () -> Unit) = runOnUiThread { if (!destroyed) action() }

    override fun onDestroy() {
        destroyed = true
        generation.incrementAndGet()
        if (::preview.isInitialized) replacePreviewBitmap(null)
        workspace?.cancelBuild()
        // Dispose only after the worker/engine has released its own active descriptors.
        worker.execute {
            try {
                val owned = workspace
                owned?.close()
                workspaceRemoved = owned?.isDisposed() ?: true
            } finally {
                disposed.countDown()
            }
        }
        worker.shutdown()
        super.onDestroy()
    }

    internal fun awaitWorkspaceRemoval(): Boolean =
        disposed.await(25, TimeUnit.SECONDS) && workspaceRemoved

    private fun pageLabel(page: PacketPage): String =
        getString(R.string.packet_proof_source_page, getString(sourceTitle(page.fixture)), page.index + 1)

    private fun sourceTitle(part: PacketFixture): Int = when (part) {
        PacketFixture.APPLICATION -> R.string.packet_proof_front
        PacketFixture.DECLARATION -> R.string.packet_proof_declaration
    }

    private fun heading(res: Int): TextView = SwStyle.text(this, SwType.BODY_SP,
        SwStyle.color(this, R.color.tok_text), bold = true).apply {
        setText(res)
        setPadding(0, dp(16), 0, dp(4))
    }

    private fun label(res: Int): TextView = label(getString(res))
    private fun label(value: String): TextView = SwStyle.text(this, SwType.BODY_SP,
        SwStyle.color(this, R.color.tok_text_2)).apply { text = value }

    private fun button(res: Int, invoke: () -> Unit): Button = Button(this).apply {
        setText(res)
        isAllCaps = false
        minimumHeight = dp(48)
        setOnClickListener { invoke() }
    }

    private fun twoButtons(first: Button, second: Button): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(first, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(second, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { marginStart = dp(8) })
    }

    private fun column(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun fullRow() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    private fun dp(n: Int) = SwStyle.dp(this, n.toFloat())

    companion object {
        private const val STATE_ORDER = "packet_folio.order"
        private const val STATE_ACTIVE = "packet_folio.active"
        private const val STATE_LIMIT = "packet_folio.limit"
        private val SLOT_IDS = intArrayOf(R.id.packetFolioSlot1, R.id.packetFolioSlot2,
            R.id.packetFolioSlot3, R.id.packetFolioSlot4)
    }
}
