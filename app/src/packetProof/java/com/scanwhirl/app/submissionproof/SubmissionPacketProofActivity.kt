package com.scanwhirl.app.submissionproof

import android.animation.ValueAnimator
import android.app.Activity
import android.content.ContentResolver
import android.net.Uri
import android.app.ActivityManager
import android.app.Dialog
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.StateListDrawable
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.method.DigitsKeyListener
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.text.NumberFormat
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Double-opt-in debug only. Default is synthetic; the separate camera trial never reads Library. */
class SubmissionPacketProofActivity : BaseActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val generation = AtomicInteger()
    private val renderGeneration = AtomicInteger()
    @Volatile private var destroyed = false
    @Volatile private var workspace: PacketProofWorkspace? = null
    private val disposed = CountDownLatch(1)
    @Volatile private var workspaceRemoved = false

    private val order = mutableListOf<PacketPage>()
    private val choices = mutableListOf<PacketPage>()
    private var cameraTrial = false
    private var sizeFlowFixture = false
    private var fixtureQueued = false
    private lateinit var capture: Button
    private var cameraTicket: String? = null
    private var scannerResult: ActivityResultLauncher<IntentSenderRequest>? = null
    private var scannerTimeout: Runnable? = null
    private var scannerLaunched = false
    private var cameraCancellation: AtomicBoolean? = null
    private var sealingCapture = false
    private var activePage: PacketPage? = null
    private data class FolioFrame(val page: PacketPage, val output: PacketPreview?)
    private var displayedFrame: FolioFrame? = null
    private val slots = mutableListOf<FolioSlot>()
    private val thumbnails = mutableMapOf<PacketPage, Bitmap>()
    private val attemptedThumbnails = mutableSetOf<PacketPage>()
    private var thumbnailPending = false
    private var thumbnailEpoch = 0
    private lateinit var scroll: ScrollView
    private lateinit var selected: LinearLayout
    private lateinit var choose: Button
    private lateinit var draftEntry: LinearLayout
    private lateinit var editControls: LinearLayout
    private lateinit var limitEditor: LinearLayout
    private lateinit var outputActions: LinearLayout
    private lateinit var outputInspect: Button
    private lateinit var changeLimit: Button
    private lateinit var outputTools: LinearLayout
    private lateinit var outputReturn: Button
    private lateinit var outputOrder: Button
    private lateinit var exactSizes: TextView
    private var lens: Dialog? = null
    private var renderedReceipt: PacketPreview? = null
    private var receiptText: CharSequence = ""
    private lateinit var moveAction: Button
    private lateinit var replaceAction: Button
    private lateinit var empty: TextView
    private lateinit var limit: EditText
    private lateinit var limitUnitButton: Button
    private var limitUnit = PacketLimitUnit.KILOBYTES
    private var applyingCheckedLimit = false
    private lateinit var status: TextView
    private lateinit var build: Button
    private lateinit var cancel: Button
    private lateinit var previewPanel: LinearLayout
    private lateinit var preview: ImageView
    private lateinit var previewPosition: TextView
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

        cameraTrial = intent.getBooleanExtra(EXTRA_CAMERA_TRIAL, false)
        sizeFlowFixture = cameraTrial && intent.getBooleanExtra(EXTRA_SIZE_FLOW_FIXTURE, false)
        if (cameraTrial) {
            // This mode can contain real page pixels. All owned sheets and the lens inherit this.
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = closeFromCamera()
            })
        } else {
            choices.addAll(PacketFixture.entries.flatMap { source -> (0..1).map { PacketPage(source, it) } })
        }

        val root = column().apply {
            setBackgroundColor(SwStyle.color(this@SubmissionPacketProofActivity, R.color.tok_bg))
        }
        val header = SwHeader.build(this, title = getString(R.string.packet_proof_title),
            onBack = { if (cameraTrial) closeFromCamera() else finish() })
        root.addView(header, fullRow())

        scroll = ScrollView(this).apply { isFillViewport = true }
        val form = column().apply { setPadding(dp(20), 0, dp(20), dp(16)) }
        scroll.addView(form, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        draftEntry = column().apply {
            addView(label(if (cameraTrial) R.string.packet_camera_hint else R.string.packet_folio_disclaimer), fullRow())
        }
        capture = button(R.string.packet_camera_first, primary = true) { beginCapture() }.apply {
            id = R.id.packetFolioCameraCapture
        }
        if (cameraTrial) draftEntry.addView(capture, spacedRow(top = 6))
        choose = button(R.string.packet_folio_choose) { choosePages() }.apply {
            id = R.id.packetFolioChoose
        }
        draftEntry.addView(choose, spacedRow(top = 6))
        empty = label(R.string.packet_proof_no_pages)
        draftEntry.addView(empty, fullRow())
        form.addView(draftEntry, fullRow())

        outputReturn = button(R.string.packet_folio_edit_packet) {
            invalidateProof()
            renderOrder()
            scroll.scrollTo(0, 0)
            choose.requestFocus()
        }.apply { id = R.id.packetFolioEditPacket }
        outputOrder = button(R.string.packet_folio_source_order) { showSourceOrder() }
            .apply { id = R.id.packetFolioSourceOrder }
        outputTools = twoButtons(outputReturn, outputOrder)
        form.addView(outputTools, fullRow())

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
            val tile = FolioSlot(index).apply { id = SLOT_IDS[index] }
            slots.add(tile)
            selected.addView(tile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT,
                1f).apply { marginStart = if (index == 0) 0 else dp(5) })
        }
        previewPanel.addView(selected, fullRow())
        moveAction = button(R.string.packet_proof_move) {
            chooseMove(activePage?.let(order::indexOf) ?: -1)
        }.apply { id = R.id.packetFolioMove }
        replaceAction = button(R.string.packet_proof_replace) {
            chooseReplacement(activePage?.let(order::indexOf) ?: -1)
        }.apply { id = R.id.packetFolioReplace }
        editControls = twoButtons(moveAction, replaceAction)
        previewPanel.addView(editControls, spacedRow(top = 4))
        form.addView(previewPanel, fullRow())

        limitEditor = column().apply {
            addView(heading(R.string.packet_folio_size_limit), fullRow())
        }
        limit = limitField(R.id.packetFolioLimit)
        limitUnitButton = button(R.string.packet_folio_unit_bytes) {
            chooseLimitUnit(limitUnit, opener = limitUnitButton) { next ->
                if (next != limitUnit && proof == null && !building) {
                    limitUnit = next
                    styleLimitUnit(limitUnitButton, limitUnit)
                    limit.error = null
                    invalidateProof()
                    renderOrder()
                }
            }
        }.apply { id = R.id.packetFolioUnit }
        limitEditor.addView(limitRow(limit, limitUnitButton), fullRow())
        form.addView(limitEditor, fullRow())
        if (!cameraTrial) restoreDraft(savedInstanceState)
        styleLimitUnit(limitUnitButton, limitUnit)
        limit.doAfterTextChanged {
            if (!applyingCheckedLimit) {
                limit.error = null
                invalidateProof()
                renderOrder()
            }
        }

        val dock = column().apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(SwStyle.color(this@SubmissionPacketProofActivity, R.color.tok_surface))
        }
        status = label(if (cameraTrial) R.string.packet_camera_first_hint else R.string.packet_proof_preparing).apply {
            id = R.id.packetFolioStatus
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        dock.addView(status, fullRow())
        exactSizes = SwStyle.text(this, 14f, SwStyle.color(this, R.color.tok_text_2)).apply {
            id = R.id.packetFolioExactSizes
        }
        dock.addView(exactSizes, fullRow())
        build = button(R.string.packet_proof_build, primary = true) {
            if (cameraTrial) promptPacketLimit(previous = null) else buildPreview()
        }.apply {
            id = R.id.packetFolioBuild
            isEnabled = false
        }
        cancel = button(android.R.string.cancel) {
            val ticket = cameraTicket
            when {
                sealingCapture -> {
                    cameraCancellation?.set(true)
                    cancel.isEnabled = false
                    status.setText(R.string.packet_camera_cancelling)
                }
                ticket != null && !scannerLaunched -> endCapture(ticket, R.string.packet_camera_cancelled)
                else -> cancelPreview()
            }
        }.apply { isVisible = false }
        dock.addView(twoButtons(build, cancel), spacedRow(top = 6))
        outputInspect = button(R.string.packet_folio_inspect) { openLens() }
            .apply { id = R.id.packetFolioInspect }
        changeLimit = button(R.string.packet_folio_change_limit) { changeCheckedLimit() }
            .apply { id = R.id.packetFolioChangeLimit }
        outputActions = twoButtons(outputInspect, changeLimit)
        dock.addView(outputActions, spacedRow(top = 6))
        root.addView(dock, fullRow())
        setContentView(root)
        root.applySystemBarsPadding()
        renderOrder()

        worker.execute {
            if (destroyed) return@execute
            try {
                if (cameraTrial && !VolatileFolioPdf.available()) {
                    publish { status.setText(R.string.packet_camera_requires_memory) }
                    return@execute
                }
                val created = PacketProofWorkspace(applicationContext, cameraTrial = cameraTrial)
                workspace = created
                if (!cameraTrial) created.prepare()
                publish {
                    ready = true
                    status.setText(if (cameraTrial && savedInstanceState != null) R.string.packet_camera_restarted
                        else draftStatus())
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
        given.getString(STATE_LIMIT)?.takeIf { it.length <= 14 }?.let { limit.setText(it) }
        limitUnit = PacketLimitUnit.entries.firstOrNull { it.name == given.getString(STATE_UNIT) }
            ?: PacketLimitUnit.KILOBYTES
        // The new workspace will re-render its sealed fixture. Prior generated output is not restored.
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (cameraTrial || !::limit.isInitialized) return
        outState.putIntArray(STATE_ORDER, order.map(choices::indexOf).toIntArray())
        outState.putInt(STATE_ACTIVE, activePage?.let(choices::indexOf) ?: -1)
        outState.putString(STATE_LIMIT, limit.text.toString().takeIf { it.length <= 14 })
        outState.putString(STATE_UNIT, limitUnit.name)
    }

    private fun renderOrder() {
        val page = activePage?.takeIf { it in order } ?: order.firstOrNull()
        activePage = page
        empty.isVisible = ready && page == null && (!cameraTrial || choices.isNotEmpty())
        previewPanel.isVisible = page != null
        refreshFolioSlots()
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
        queueThumbnail()
    }

    private fun draftStatus(): Int {
        if (cameraTrial) {
            return when (nextCameraGroup()) {
                PacketFixture.APPLICATION -> R.string.packet_camera_first_hint
                PacketFixture.DECLARATION -> R.string.packet_camera_second_hint
                null -> if (order.map { it.fixture }.toSet().size == 2) R.string.packet_proof_not_checked
                    else R.string.packet_camera_choose_both
            }
        }
        return if (order.map { it.fixture }.toSet().size == 2) R.string.packet_proof_not_checked
            else R.string.packet_proof_choose_both
    }

    private fun nextCameraGroup(): PacketFixture? =
        PacketFixture.entries.firstOrNull { source -> choices.none { it.fixture == source } }

    private fun closeFromCamera() {
        if (choices.isEmpty() && !sealingCapture) {
            finish()
            return
        }
        SwSheet.builder(this)
            .setTitle(R.string.packet_camera_discard_title)
            .setPrimary(R.string.packet_camera_discard) { finish() }
            .setSecondary(R.string.packet_camera_keep_editing)
            .build().showForFolio()
    }

    private fun beginCapture() {
        if (!cameraTrial || sizeFlowFixture || !ready || building || cameraTicket != null || proof != null ||
            destroyed || isFinishing) return
        val source = nextCameraGroup() ?: return
        val ticket = UUID.randomUUID().toString()
        cameraTicket = ticket
        status.setText(R.string.packet_camera_opening)
        scannerTimeout = Runnable { endCapture(ticket, R.string.packet_camera_unavailable) }
            .also { capture.postDelayed(it, 20_000L) }
        updateControls()
        try {
            // New one-use registry key per request. Never bind the old request to a restored
            // Activity or accept data from an incoming Intent, gallery, or the app's regular scan.
            scannerResult = activityResultRegistry.register(
                "packet-camera-$ticket", ActivityResultContracts.StartIntentSenderForResult()
            ) { result ->
                if (cameraTicket == ticket && !destroyed && !isFinishing) {
                    scannerResult?.unregister()
                    scannerResult = null
                    if (result.resultCode != Activity.RESULT_OK) {
                        endCapture(ticket, R.string.packet_camera_cancelled)
                    } else {
                        val uris: List<Uri?>? = try {
                            GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pages
                                ?.map { it?.imageUri }
                        } catch (_: RuntimeException) { null }
                        if (uris == null || uris.size !in 1..PacketCameraIntake.MAX_GROUP_PAGES ||
                            uris.distinct().size != uris.size ||
                            uris.any { it == null || it.scheme != ContentResolver.SCHEME_CONTENT ||
                                it.authority.isNullOrBlank() }) {
                            endCapture(ticket, R.string.packet_camera_failed)
                        } else {
                            sealCapture(ticket, source, uris.map { requireNotNull(it) })
                        }
                    }
                }
            }
            val options = GmsDocumentScannerOptions.Builder()
                .setGalleryImportAllowed(false)
                .setPageLimit(PacketCameraIntake.MAX_GROUP_PAGES)
                .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_BASE).build()
            GmsDocumentScanning.getClient(options).getStartScanIntent(this)
                .addOnSuccessListener { sender ->
                    if (cameraTicket == ticket && !destroyed && !isFinishing) {
                        try {
                            clearScannerTimeout()
                            scannerLaunched = true
                            updateControls()
                            requireNotNull(scannerResult).launch(IntentSenderRequest.Builder(sender).build())
                        } catch (_: RuntimeException) {
                            endCapture(ticket, R.string.packet_camera_unavailable)
                        }
                    }
                }
                .addOnFailureListener { endCapture(ticket, R.string.packet_camera_unavailable) }
                .addOnCanceledListener { endCapture(ticket, R.string.packet_camera_cancelled) }
        } catch (_: RuntimeException) {
            endCapture(ticket, R.string.packet_camera_unavailable)
        }
    }

    private fun sealCapture(ticket: String, source: PacketFixture, uris: List<Uri>) {
        val owner = workspace ?: run { endCapture(ticket, R.string.packet_camera_failed); return }
        sealingCapture = true
        val cancelled = AtomicBoolean()
        cameraCancellation = cancelled
        status.setText(R.string.packet_camera_processing)
        updateControls()
        worker.execute {
            val pages = try {
                owner.sealCameraGroup(source, uris.map { uri ->
                    { requireNotNull(applicationContext.contentResolver.openInputStream(uri)) }
                }, cancelled::get)
            } catch (_: CancellationException) {
                publish { endCapture(ticket, R.string.packet_camera_cancelled) }
                return@execute
            } catch (_: Exception) {
                publish { endCapture(ticket, R.string.packet_camera_failed) }
                return@execute
            } catch (_: OutOfMemoryError) {
                publish { endCapture(ticket, R.string.packet_camera_failed) }
                return@execute
            }
            publish {
                if (cameraTicket == ticket && !isFinishing) {
                    if (cancelled.get()) {
                        // Cancel can race the worker's commit while this UI result is queued.
                        // Keep the draft unchanged and do not re-enable another capture until removed.
                        worker.execute {
                            owner.discardCameraGroup(source)
                            publish { endCapture(ticket, R.string.packet_camera_cancelled) }
                        }
                        return@publish
                    }
                    // A successful batch first becomes visible here, after all pages are verified.
                    choices.addAll(pages)
                    order.addAll(pages)
                    if (activePage == null) activePage = order.firstOrNull()
                    cameraTicket = null
                    scannerLaunched = false
                    cameraCancellation = null
                    sealingCapture = false
                    invalidateProof()
                    renderOrder()
                }
            }
        }
    }

    /**
     * Existing debug-only Activity, explicit same-app instrumentation instance. Ignores
     * caller bytes and cannot start the camera in this mode; always builds its own two pages.
     */
    internal fun installSizeFlowFixtureIfReady(): Boolean {
        check(BuildConfig.TEST_BUILD && sizeFlowFixture && cameraTrial)
        if (fixtureQueued) return true
        val owner = workspace ?: return false
        if (!ready || destroyed || isFinishing) return false
        check(!building && cameraTicket == null && order.isEmpty())
        fixtureQueued = true
        worker.execute {
            try {
                val first = owner.sealCameraGroup(PacketFixture.APPLICATION,
                    listOf({ VolatileFolioSizeUiProbe.generatedJpeg(0xff075d70.toInt()).inputStream() }))
                val second = owner.sealCameraGroup(PacketFixture.DECLARATION,
                    listOf({ VolatileFolioSizeUiProbe.generatedJpeg(0xff632c83.toInt()).inputStream() }))
                publish {
                    choices.addAll(first + second)
                    order.addAll(first + second)
                    activePage = order.first()
                    invalidateProof()
                    renderOrder()
                }
            } catch (_: Exception) {
                publish { status.setText(R.string.packet_proof_failed) }
            }
        }
        return true
    }

    private fun clearScannerTimeout() {
        scannerTimeout?.let(capture::removeCallbacks)
        scannerTimeout = null
    }

    private fun endCapture(ticket: String, message: Int) {
        if (cameraTicket != ticket || destroyed || isFinishing) return
        scannerResult?.unregister()
        scannerResult = null
        clearScannerTimeout()
        scannerLaunched = false
        cameraTicket = null
        cameraCancellation = null
        sealingCapture = false
        status.setText(message)
        renderOrder()
    }

    private fun choosePages() {
        if (!ready || building || cameraTicket != null) return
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
            .build().setOnDismissListener { choose.requestFocus() }.showForFolio()
    }

    private fun chooseMove(index: Int) {
        if (building || cameraTicket != null || index !in order.indices) return
        val destinations = listOf(index - 1, index + 1).filter { it in order.indices }
        SwSheet.builder(this)
            .setTitle(R.string.packet_proof_move)
            .setOptions(destinations.map {
                getString(if (it < index) R.string.packet_proof_earlier else R.string.packet_proof_later)
            }) { which, _ -> move(index, destinations[which]) }
            .setSecondary(android.R.string.cancel)
            .build().showForFolio()
    }

    private fun chooseReplacement(index: Int) {
        if (building || cameraTicket != null || index !in order.indices) return
        val available = choices.filter { it !in order }
        if (available.isEmpty()) return
        SwSheet.builder(this)
            .setTitle(R.string.packet_proof_replace)
            .setOptions(available.map(::pageLabel)) { which, _ ->
                replace(index, available[which])
            }
            .setSecondary(android.R.string.cancel)
            .build().showForFolio()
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
        val checked = proof
        val canChoose = ready && !building && cameraTicket == null && checked == null
        val nextCapture = if (cameraTrial) nextCameraGroup() else null
        capture.isVisible = nextCapture != null && checked == null && !sizeFlowFixture
        capture.isEnabled = canChoose && nextCapture != null
        capture.setText(if (nextCapture == PacketFixture.DECLARATION) R.string.packet_camera_second
            else R.string.packet_camera_first)
        choose.isVisible = !cameraTrial || choices.isNotEmpty()
        val current = checked != null && renderedReceipt === checked
        draftEntry.isVisible = checked == null
        editControls.isVisible = checked == null
        limitEditor.isVisible = checked == null && order.isNotEmpty() && !cameraTrial
        outputTools.isVisible = checked != null
        outputActions.isVisible = checked != null
        exactSizes.isVisible = current
        build.isVisible = checked == null
        choose.isEnabled = canChoose
        moveAction.isEnabled = canChoose && order.size > 1
        replaceAction.isEnabled = canChoose && order.isNotEmpty() && order.size < choices.size
        limit.isEnabled = canChoose
        limitUnitButton.isEnabled = canChoose
        build.isEnabled = canChoose && order.map { it.fixture }.toSet().size == 2
        val openingScanner = cameraTicket != null && !scannerLaunched
        cancel.isVisible = building || sealingCapture || openingScanner
        cancel.isEnabled = openingScanner || building || (sealingCapture && cameraCancellation?.get() != true)
        outputOrder.isEnabled = current
        outputInspect.isEnabled = current && displayedImage != null && displayedFrame?.output === checked
        changeLimit.isEnabled = current
        styleAction(outputInspect, primary = checked?.fitsLimit == true)
        styleAction(changeLimit, primary = checked?.fitsLimit == false)
        status.setTextColor(SwStyle.color(this, when {
            !current -> R.color.tok_text_2
            checked?.fitsLimit == true -> R.color.tok_ok
            else -> R.color.tok_danger
        }))
    }

    private fun buildPreview() {
        if (!ready || building || cameraTicket != null) return
        val maximum = PacketSizeRule.parse(limit.text.toString(), limitUnit)
        if (maximum == null) {
            limit.error = getString(R.string.packet_folio_bad_size)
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
                        status.setText(R.string.packet_folio_rendering)
                        receiptText = checked.pages.mapIndexed { i, page ->
                            getString(R.string.packet_proof_slot, i + 1, pageLabel(page))
                        }.joinToString("\n")
                        renderOrder()
                        scroll.post { if (proof === checked) scroll.scrollTo(0, 0) }
                    }
                }
            } catch (_: CancellationException) {
                publish { showFailure(ticket, R.string.packet_proof_cancelled) }
            } catch (_: PacketProofWorkspace.StaleFixture) {
                publish { showFailure(ticket, staleMessage()) }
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
        if (message == staleMessage()) clearThumbnails()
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
                        if (checked != null && renderedReceipt !== checked) {
                            renderedReceipt = checked
                            status.setText(if (checked.fitsLimit) R.string.packet_folio_fit_short
                                else R.string.packet_folio_over_short)
                            exactSizes.text = getString(R.string.packet_folio_exact_sizes,
                                formattedBytes(checked.bytes), formattedBytes(checked.limit))
                            revealPaper()
                        }
                        updateControls()
                        queueThumbnail()
                    } else bitmap.recycle()
                }
            } catch (_: CancellationException) {
                // Returning to the latest state is driven by the button/state change, not a delay.
            } catch (_: PacketProofWorkspace.StaleFixture) {
                publish { showRenderFailure(frame, ticket, rendering, staleMessage()) }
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
            if (message == staleMessage()) clearThumbnails()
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
        renderedReceipt = null
        receiptText = ""
        workspace?.let { owner -> worker.execute { owner.dropPreview() } }
        if (ready && !building) status.setText(if (cameraTrial) draftStatus()
            else R.string.packet_proof_not_checked)
    }

    private fun replacePreviewBitmap(bitmap: Bitmap?) {
        lens?.dismiss()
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
        cameraTicket = null
        cameraCancellation?.set(true)
        cameraCancellation = null
        if (::capture.isInitialized) clearScannerTimeout()
        scannerResult?.unregister()
        scannerResult = null
        generation.incrementAndGet()
        if (::preview.isInitialized) replacePreviewBitmap(null)
        clearThumbnails()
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
        PacketFixture.APPLICATION -> if (cameraTrial) R.string.packet_camera_source_a else R.string.packet_proof_front
        PacketFixture.DECLARATION -> if (cameraTrial) R.string.packet_camera_source_b else R.string.packet_proof_declaration
    }

    private fun staleMessage(): Int = if (cameraTrial) R.string.packet_camera_stale
        else R.string.packet_proof_stale

    private fun heading(res: Int): TextView = SwStyle.text(this, SwType.BODY_SP,
        SwStyle.color(this, R.color.tok_text), bold = true).apply {
        setText(res)
        setPadding(0, dp(16), 0, dp(4))
    }

    private fun label(res: Int): TextView = label(getString(res))
    private fun label(value: String): TextView = SwStyle.text(this, SwType.BODY_SP,
        SwStyle.color(this, R.color.tok_text_2)).apply { text = value }

    private fun button(res: Int, primary: Boolean = false, invoke: () -> Unit): Button = Button(this).apply {
        setText(res)
        isAllCaps = false
        minimumHeight = dp(48)
        minHeight = dp(48)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setTextSize(14f)
        styleAction(this, primary)
        setOnClickListener { invoke() }
        SwStyle.asButton(this)
    }

    private fun styleAction(control: Button, primary: Boolean) {
        val ctx = this
        control.backgroundTintList = null
        val bg = SwStyle.color(this, if (primary) R.color.tok_accent else R.color.tok_surface)
        val edge = SwStyle.color(this, R.color.tok_hairline_functional)
        control.background = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), SwStyle.rounded(ctx,
                SwStyle.color(ctx, R.color.tok_surface), 10f, edge))
            addState(intArrayOf(), SwStyle.rounded(ctx, bg, 10f, if (primary) null else edge))
        }
        val label = SwStyle.color(this, if (primary) R.color.tok_on_accent else R.color.tok_text)
        val disabled = SwStyle.color(this, R.color.tok_text_2)
        control.setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(disabled, label)))
        control.foreground = if (control.hasFocus()) SwStyle.focusOutline(this, 10f)
            else SwStyle.pressRipple(this, 10f)
        control.setOnFocusChangeListener { v, focused ->
            v.foreground = if (focused) SwStyle.focusOutline(ctx, 10f) else SwStyle.pressRipple(ctx, 10f)
        }
    }

    private fun formattedBytes(n: Long): String = NumberFormat.getIntegerInstance(
        resources.configuration.locales[0]).format(n)

    private fun showSourceOrder() {
        if (proof == null || renderedReceipt !== proof || receiptText.isBlank()) return
        SwSheet.builder(this)
            .setTitle(R.string.packet_folio_source_order)
            .setMessage(receiptText)
            .setPrimary(android.R.string.ok)
            .build().setOnDismissListener { outputOrder.requestFocus() }.showForFolio()
    }

    private fun changeCheckedLimit() {
        promptPacketLimit(proof ?: return)
    }

    private fun promptPacketLimit(previous: PacketPreview?) {
        val firstCheck = previous == null
        if (!ready || building || cameraTicket != null) return
        if (firstCheck) {
            if (!cameraTrial || order.map { it.fixture }.toSet().size != 2) return
        } else if (renderedReceipt !== previous) return
        val openingGeneration = generation.get()
        val opener = if (firstCheck) build else changeLimit
        fun stillCurrent(): Boolean = !destroyed && !isFinishing && ready &&
            !building && cameraTicket == null && generation.get() == openingGeneration &&
            proof === previous
        if (!stillCurrent()) return
        var proposedUnit = limitUnit
        val field = limitField(R.id.packetFolioRecheckLimit).apply {
            setText(limit.text)
            setSelectAllOnFocus(true)
        }
        lateinit var unitControl: Button
        unitControl = button(unitLabel(proposedUnit)) {
            chooseLimitUnit(proposedUnit, opener = unitControl) { next ->
                if (stillCurrent()) {
                    proposedUnit = next
                    field.error = null
                    styleLimitUnit(unitControl, proposedUnit)
                }
            }
        }.apply { id = R.id.packetFolioRecheckUnit }
        styleLimitUnit(unitControl, proposedUnit)
        lateinit var sheet: SwSheet
        sheet = SwSheet.builder(this)
            .setTitle(if (firstCheck) R.string.packet_folio_size_limit else R.string.packet_folio_change_limit)
            .setContent(limitRow(field, unitControl))
            .setPrimaryStayOpen(if (firstCheck) R.string.packet_proof_build else R.string.packet_folio_check_again) {
                if (!stillCurrent()) return@setPrimaryStayOpen
                val typed = field.text?.toString().orEmpty()
                if (PacketSizeRule.parse(typed, proposedUnit) == null) {
                    field.error = getString(R.string.packet_folio_bad_size)
                    field.requestFocus()
                } else {
                    sheet.dismiss()
                    applyingCheckedLimit = true
                    try {
                        limitUnit = proposedUnit
                        limit.setText(typed)
                        styleLimitUnit(limitUnitButton, limitUnit)
                    } finally { applyingCheckedLimit = false }
                    buildPreview()
                }
            }
            .setSecondary(android.R.string.cancel)
            .build().setOnDismissListener { if (stillCurrent() && opener.isShown) opener.requestFocus() }
        sheet.showForFolio()
    }

    private fun limitField(resId: Int) = EditText(this).apply {
        id = resId
        isSaveEnabled = false
        keyListener = DigitsKeyListener.getInstance("0123456789.\u0966\u0967\u0968\u0969\u096A\u096B\u096C\u096D\u096E\u096F")
        setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        isSingleLine = true
        minHeight = dp(48)
        hint = getString(R.string.packet_folio_size_hint)
        contentDescription = getString(R.string.packet_folio_size_limit)
    }

    private fun limitRow(field: EditText, unit: Button) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(unit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
    }

    private fun unitLabel(unit: PacketLimitUnit): Int = when (unit) {
        PacketLimitUnit.BYTES -> R.string.packet_folio_unit_bytes
        PacketLimitUnit.KILOBYTES -> R.string.packet_folio_unit_kb
        PacketLimitUnit.MEGABYTES -> R.string.packet_folio_unit_mb
    }

    private fun styleLimitUnit(button: Button, unit: PacketLimitUnit) {
        button.setText(unitLabel(unit))
        button.minWidth = dp(60)
        button.contentDescription = getString(R.string.packet_folio_unit_name, getString(unitLabel(unit)))
    }

    private fun chooseLimitUnit(current: PacketLimitUnit, opener: Button, selected: (PacketLimitUnit) -> Unit) {
        val options = PacketLimitUnit.entries
        SwSheet.builder(this)
            .setTitle(R.string.packet_folio_units)
            .setMessage(R.string.packet_folio_decimal_units)
            .setOptions(options.map { getString(unitLabel(it)) }, checked = options.indexOf(current)) { i, _ ->
                selected(options[i])
            }
            .setSecondary(android.R.string.cancel)
            .build().setOnDismissListener { if (opener.isShown) opener.requestFocus() }.showForFolio()
    }

    private fun SwSheet.showForFolio() {
        if (this@SubmissionPacketProofActivity.window.attributes.flags and
            WindowManager.LayoutParams.FLAG_SECURE != 0) secure()
        show()
    }

    private fun refreshFolioSlots() {
        slots.forEachIndexed { index, slot ->
            val page = order.getOrNull(index)
            slot.isVisible = page != null
            slot.isEnabled = page != null && !building && cameraTicket == null
            if (page != null) slot.bind(page, activePage == page, thumbnails[page], order.size)
        }
    }

    private fun queueThumbnail() {
        val owner = workspace ?: return
        if (!ready || building || cameraTicket != null || proof != null || destroyed || thumbnailPending ||
            getSystemService(ActivityManager::class.java)?.isLowRamDevice == true) return
        val next = order.firstOrNull { it !in attemptedThumbnails } ?: return
        attemptedThumbnails.add(next)
        val epoch = thumbnailEpoch
        thumbnailPending = true
        worker.execute {
            var interrupted = false
            val bitmap = try { owner.renderSourceThumbnail(next) }
            catch (_: CancellationException) { interrupted = true; null }
            catch (_: Exception) { null }
            catch (_: OutOfMemoryError) { null }
            runOnUiThread {
                thumbnailPending = false
                if (destroyed || epoch != thumbnailEpoch) bitmap?.recycle()
                else {
                    if (bitmap != null) thumbnails[next] = bitmap
                    if (interrupted) attemptedThumbnails.remove(next)
                    refreshFolioSlots()
                    // A foreground render may clear a canceled session first. Do not retry in a loop.
                    if (!interrupted) queueThumbnail()
                }
            }
        }
    }

    private fun clearThumbnails() {
        thumbnailEpoch++
        slots.forEach(FolioSlot::unbindThumbnail)
        thumbnails.values.forEach(Bitmap::recycle)
        thumbnails.clear()
        attemptedThumbnails.addAll(choices)
    }

    private inner class FolioSlot(private val index: Int) : LinearLayout(this@SubmissionPacketProofActivity) {
        private val picture = ImageView(context).apply {
            id = THUMB_IDS[index]
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val caption = SwStyle.text(context, 13f, SwStyle.color(context, R.color.tok_text_2),
            bold = true).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            minimumWidth = dp(48)
            minimumHeight = dp(64)
            setPadding(dp(4), dp(5), dp(4), dp(4))
            addView(picture, LayoutParams(LayoutParams.MATCH_PARENT, dp(38)))
            addView(caption, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            SwStyle.asButton(this)
            setOnClickListener {
                val next = order.getOrNull(index) ?: return@setOnClickListener
                activePage = next
                renderOrder()
            }
            foreground = SwStyle.pressRipple(context, 10f)
            setOnFocusChangeListener { view, focused ->
                view.foreground = if (focused) SwStyle.focusOutline(context, 10f)
                    else SwStyle.pressRipple(context, 10f)
            }
        }

        fun bind(page: PacketPage, active: Boolean, bitmap: Bitmap?, count: Int) {
            isSelected = active
            picture.isVisible = bitmap != null
            picture.setImageBitmap(bitmap)
            caption.text = getString(R.string.packet_folio_keyed_slot, index + 1, page.marker)
            caption.setTextColor(SwStyle.color(context, if (active) R.color.tok_accent else R.color.tok_text))
            background = SwStyle.rounded(context,
                SwStyle.color(context, if (active) R.color.tok_accent_soft else R.color.tok_surface), 10f,
                SwStyle.color(context, if (active) R.color.tok_accent else R.color.tok_hairline_functional))
            contentDescription = getString(R.string.packet_folio_index, index + 1, count, pageLabel(page))
            ViewCompat.setStateDescription(this, if (active) getString(R.string.packet_folio_selected) else null)
        }

        fun unbindThumbnail() {
            picture.setImageDrawable(null)
            picture.isVisible = false
        }
    }

    private fun openLens() {
        val frame = displayedFrame ?: return
        val checked = proof ?: return
        val bitmap = displayedImage ?: return
        if (frame.output !== checked || renderedReceipt !== checked || lens != null) return
        val actualPage = order.indexOf(frame.page)
        if (actualPage !in checked.pages.indices) return
        val dlg = Dialog(this, android.R.style.Theme_Material_NoActionBar)
        lens = dlg
        val holder = column().apply {
            setBackgroundColor(SwStyle.color(this@SubmissionPacketProofActivity, R.color.tok_bg))
        }
        val title = getString(R.string.packet_folio_output_page, actualPage + 1, checked.pages.size)
        holder.addView(SwHeader.build(this, title = title, onBack = { dlg.dismiss() }), fullRow())
        val stage = FrameLayout(this)
        holder.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        var enlarged = false
        lateinit var zoom: Button
        fun paint() {
            stage.removeAllViews()
            val paperWidth = dp(resources.configuration.screenWidthDp * 2)
            val paperHeight = (paperWidth.toLong() * bitmap.height / bitmap.width).toInt()
            val image = if (enlarged) {
                // Each ScrollView measures its scrolling axis with an unbounded spec. A
                // plain ImageView can then shrink to its bitmap's intrinsic (non-zoomed)
                // size. Publish the real enlarged extent so the bottom of the paper is reachable.
                object : ImageView(this@SubmissionPacketProofActivity) {
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        setMeasuredDimension(paperWidth, paperHeight)
                    }
                }
            } else ImageView(this@SubmissionPacketProofActivity)
            image.apply {
                id = R.id.packetFolioLensPaper
                contentDescription = getString(R.string.packet_folio_source, pageLabel(frame.page))
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(bitmap)
            }
            if (!enlarged) {
                stage.addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT))
            } else {
                val vertical = ScrollView(this).apply { id = R.id.packetFolioLensVertical }
                val horizontal = HorizontalScrollView(this).apply { id = R.id.packetFolioLensHorizontal }
                vertical.addView(image, FrameLayout.LayoutParams(paperWidth, paperHeight))
                horizontal.addView(vertical, FrameLayout.LayoutParams(paperWidth, ViewGroup.LayoutParams.MATCH_PARENT))
                stage.addView(horizontal, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT))
            }
            zoom.setText(if (enlarged) R.string.packet_folio_fit_page else R.string.packet_folio_enlarge)
        }
        zoom = button(R.string.packet_folio_enlarge, primary = true) {
            enlarged = !enlarged
            paint()
        }.apply { id = R.id.packetFolioLensZoom }
        holder.addView(zoom, spacedRow(top = 4).apply { marginStart = dp(16); marginEnd = dp(16) })
        holder.applySystemBarsPadding()
        dlg.setContentView(holder)
        dlg.setOnDismissListener {
            stage.removeAllViews()
            if (lens === dlg) lens = null
            if (!destroyed && outputInspect.isEnabled) outputInspect.requestFocus()
        }
        dlg.window?.apply {
            if (this@SubmissionPacketProofActivity.window.attributes.flags and
                WindowManager.LayoutParams.FLAG_SECURE != 0) addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            setBackgroundDrawable(ColorDrawable(SwStyle.color(this@SubmissionPacketProofActivity, R.color.tok_bg)))
        }
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        paint()
    }

    private fun spacedRow(top: Int): LinearLayout.LayoutParams = fullRow().apply { topMargin = dp(top) }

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
        internal const val EXTRA_CAMERA_TRIAL = "com.scanwhirl.app.private_folio_camera"
        internal const val EXTRA_SIZE_FLOW_FIXTURE = "com.scanwhirl.app.folio_size_flow_fixture"
        private const val STATE_ORDER = "packet_folio.order"
        private const val STATE_ACTIVE = "packet_folio.active"
        private const val STATE_LIMIT = "packet_folio.limit"
        private const val STATE_UNIT = "packet_folio.unit"
        private val SLOT_IDS = intArrayOf(R.id.packetFolioSlot1, R.id.packetFolioSlot2,
            R.id.packetFolioSlot3, R.id.packetFolioSlot4)
        private val THUMB_IDS = intArrayOf(R.id.packetFolioThumb1, R.id.packetFolioThumb2,
            R.id.packetFolioThumb3, R.id.packetFolioThumb4)
    }
}
