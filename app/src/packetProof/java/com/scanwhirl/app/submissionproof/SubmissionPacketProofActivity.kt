package com.scanwhirl.app.submissionproof

import android.graphics.Bitmap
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
    private val toggles = linkedMapOf<PacketPage, CheckBox>()
    private lateinit var scroll: ScrollView
    private lateinit var selected: LinearLayout
    private lateinit var limit: EditText
    private lateinit var status: TextView
    private lateinit var build: Button
    private lateinit var cancel: Button
    private lateinit var previewPanel: LinearLayout
    private lateinit var preview: ImageView
    private lateinit var previewPosition: TextView
    private lateinit var receipt: TextView
    private lateinit var previous: Button
    private lateinit var next: Button
    private var proof: PacketPreview? = null
    private var displayedImage: Bitmap? = null
    private var pageIndex = 0
    private var ready = false
    private var building = false
    private var syncingChoices = false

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

        form.addView(label(R.string.packet_proof_disclaimer))
        form.addView(heading(R.string.packet_proof_source_picks))
        for (part in PacketFixture.entries) {
            form.addView(heading(sourceTitle(part)))
            for (index in 0..1) {
                val page = PacketPage(part, index)
                val box = CheckBox(this).apply {
                    text = pageLabel(page)
                    minimumHeight = dp(48)
                    isEnabled = false
                    setOnCheckedChangeListener { _, checked ->
                        if (!syncingChoices) {
                            if (checked) {
                                if (page !in order) order.add(page)
                            } else order.remove(page)
                            invalidateProof()
                            renderOrder()
                        }
                    }
                }
                toggles[page] = box
                form.addView(box, fullRow())
            }
        }

        form.addView(heading(R.string.packet_proof_order))
        selected = column()
        form.addView(selected, fullRow())

        form.addView(heading(R.string.packet_proof_limit))
        limit = EditText(this).apply {
            keyListener = DigitsKeyListener.getInstance("0123456789०१२३४५६७८९")
            setRawInputType(InputType.TYPE_CLASS_NUMBER)
            isSingleLine = true
            minHeight = dp(48)
            hint = getString(R.string.packet_proof_limit_hint)
            contentDescription = getString(R.string.packet_proof_limit)
        }
        form.addView(limit, fullRow())
        form.addView(label(R.string.packet_proof_limit_note))
        limit.doAfterTextChanged {
            limit.error = null
            invalidateProof()
            updateControls()
        }

        previewPanel = column().apply { isVisible = false }
        previewPanel.addView(heading(R.string.packet_proof_preview))
        previewPosition = label(R.string.packet_proof_preview)
        previewPanel.addView(previewPosition)
        preview = ImageView(this).apply {
            minimumHeight = dp(220)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(SwStyle.color(this@SubmissionPacketProofActivity, R.color.tok_canvas))
        }
        previewPanel.addView(preview, fullRow())
        previous = button(R.string.kit_previous_page) { showPreviewPage(pageIndex - 1) }
        next = button(R.string.kit_next_page) { showPreviewPage(pageIndex + 1) }
        previewPanel.addView(twoButtons(previous, next))
        receipt = label(R.string.packet_proof_receipt)
        previewPanel.addView(receipt)
        form.addView(previewPanel, fullRow())

        val dock = column().apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(SwStyle.color(this@SubmissionPacketProofActivity, R.color.tok_surface))
        }
        status = label(R.string.packet_proof_preparing).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        dock.addView(status, fullRow())
        build = button(R.string.packet_proof_build) {
            if (proof != null) scroll.smoothScrollTo(0, previewPanel.top) else buildPreview()
        }.apply { isEnabled = false }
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
                    status.setText(R.string.packet_proof_choose_both)
                    updateControls()
                }
            } catch (_: Exception) {
                publish { status.setText(R.string.packet_proof_failed) }
            } catch (_: OutOfMemoryError) {
                publish { status.setText(R.string.packet_proof_failed) }
            }
        }
    }

    private fun renderOrder() {
        selected.removeAllViews()
        if (order.isEmpty()) selected.addView(label(R.string.packet_proof_no_pages))
        for ((index, page) in order.withIndex()) {
            selected.addView(label(getString(R.string.packet_proof_slot, index + 1, pageLabel(page))))
            val move = button(R.string.packet_proof_move) { chooseMove(index) }.apply {
                contentDescription = getString(R.string.packet_proof_move_page, pageLabel(page))
                isEnabled = !building && order.size > 1
            }
            val replace = button(R.string.packet_proof_replace) { chooseReplacement(index) }.apply {
                contentDescription = getString(R.string.packet_proof_replace_page, pageLabel(page))
                isEnabled = !building && order.size < toggles.size
            }
            selected.addView(twoButtons(move, replace))
        }
        updateControls()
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
        val available = toggles.keys.filter { it !in order }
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
        syncingChoices = true
        try {
            toggles.forEach { (page, box) -> box.isChecked = page in order }
        } finally {
            syncingChoices = false
        }
        invalidateProof()
        renderOrder()
    }

    private fun move(from: Int, to: Int) {
        if (building || from !in order.indices || to !in order.indices) return
        order.add(to, order.removeAt(from))
        invalidateProof()
        renderOrder()
    }

    private fun updateControls() {
        val canChoose = ready && !building
        toggles.values.forEach { it.isEnabled = canChoose }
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
                        previewPanel.isVisible = true
                        showPreviewPage(0)
                        renderOrder()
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

    private fun showPreviewPage(index: Int) {
        val checked = proof ?: return
        if (index !in checked.pages.indices) return
        val session = workspace ?: return
        val ticket = generation.get()
        val rendering = renderGeneration.incrementAndGet()
        pageIndex = index
        replacePreviewBitmap(null)
        previewPosition.text = getString(R.string.kit_page_of, index + 1, checked.pages.size)
        previous.isEnabled = index > 0
        next.isEnabled = index < checked.pages.lastIndex
        worker.execute {
            if (destroyed || ticket != generation.get() || rendering != renderGeneration.get()) return@execute
            try {
                val bitmap = session.render(checked, index)
                runOnUiThread {
                    if (!destroyed && proof === checked && ticket == generation.get() &&
                        rendering == renderGeneration.get() && pageIndex == index) {
                        replacePreviewBitmap(bitmap)
                        preview.contentDescription = pageLabel(checked.pages[index])
                    } else bitmap.recycle()
                }
            } catch (_: PacketProofWorkspace.StaleFixture) {
                publish { if (proof === checked) showFailure(ticket, R.string.packet_proof_stale) }
            } catch (_: Exception) {
                publish { if (proof === checked) showFailure(ticket, R.string.packet_proof_failed) }
            } catch (_: OutOfMemoryError) {
                publish { if (proof === checked) showFailure(ticket, R.string.packet_proof_failed) }
            }
        }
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
        proof = null
        previewPanel.isVisible = false
        replacePreviewBitmap(null)
        workspace?.let { owner -> worker.execute { owner.dropPreview() } }
        if (ready && !building) status.setText(R.string.packet_proof_not_checked)
    }

    private fun replacePreviewBitmap(bitmap: Bitmap?) {
        preview.setImageBitmap(bitmap)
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
}
