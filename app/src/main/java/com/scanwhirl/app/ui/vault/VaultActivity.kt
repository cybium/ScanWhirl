package com.scanwhirl.app.ui.vault

import android.content.Context
import android.graphics.BitmapFactory
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.format.Formatter
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.scanwhirl.app.R
import com.scanwhirl.app.ScanWhirlApp
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.store.vault.VaultCrypto
import com.scanwhirl.app.store.vault.VaultKeyChallenge
import com.scanwhirl.app.store.vault.VaultKeyInvalidatedException
import com.scanwhirl.app.store.vault.VaultLockedException
import com.scanwhirl.app.store.vault.VaultPendingException
import com.scanwhirl.app.store.vault.VaultStaleReplacementException
import com.scanwhirl.app.store.vault.VaultStore
import com.scanwhirl.app.store.vault.VaultSession
import com.scanwhirl.app.ui.BaseActivity
import com.scanwhirl.app.ui.PdfViewerActivity
import com.scanwhirl.app.ui.applySystemBarsPadding
import com.scanwhirl.app.ui.kit.PasswordField
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.bindCredentialSubmit
import com.scanwhirl.app.util.AppLocale
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.SafeDestination
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v2 UI: 04_vault — the encrypted Vault tab (design §4.1).
 *
 * Setup: passcode ×2 → the recovery code is shown once → the user types its first 4
 * characters back. Unlock: fingerprint/face or the Vault passcode. The biometric path is
 * `androidx.biometric.BiometricPrompt` with a CryptoObject wrapping the auth-bound Keystore
 * cipher, so the vault key is unwrapped only by a successful BIOMETRIC_STRONG authentication;
 * the passcode (with its five-try lockout) works on every device and is always the fallback.
 * Files come from the library, are encrypted into `filesDir/vault2`, verified, then the plain
 * library copy is purged. Backup and restore use the `.swvault` container and the recovery code
 * alone.
 *
 * DEVICE-UNPROVEN: the real prompt, the hardware Keystore cipher, and KeyPermanentlyInvalidated
 * behaviour. Robolectric tests use [fingerprintStarter] and the `VaultKeys` fake.
 */
class VaultActivity : BaseActivity() {

    companion object {
        /** Test seams for the three distinct move-back failure outcomes. Always null/false in the app. */
        @JvmField
        @androidx.annotation.VisibleForTesting
        var failCreateForTest: Throwable? = null

        @JvmField
        @androidx.annotation.VisibleForTesting
        var failVerifyForTest: Boolean = false

        @JvmField
        @androidx.annotation.VisibleForTesting
        var failRemoveForTest: Throwable? = null

        /** Test seam: a VaultStore built with the fake Keystore and a small PBKDF2 count. */
        @Volatile
        internal var storeOverride: VaultStore? = null

        /**
         * Test seam: the machine's answer instead of `BiometricManager.canAuthenticate`
         * (Robolectric has no biometric hardware).
         */
        @Volatile
        internal var biometricStatusOverride: Int? = null

        /**
         * Test seam: runs the fingerprint prompt instead of `BiometricPrompt` and returns
         * whether the user authenticated (the real prompt reports through callbacks).
         */
        @Volatile
        internal var fingerprintStarter: ((VaultKeyChallenge) -> Boolean)? = null

        /**
         * Test seam: where this screen's key derivation (PBKDF2, CPU) and file/provider work run.
         * Null in the app, which keeps [Dispatchers.Default] and [Dispatchers.IO]. Robolectric
         * tests install a test dispatcher on one scheduler, so the setup/unlock/commit
         * continuation is drained explicitly (see `WorkIdle`) instead of racing a wall clock.
         */
        @JvmField
        @androidx.annotation.VisibleForTesting
        internal var workDispatcherOverride: kotlinx.coroutines.CoroutineDispatcher? = null

        /** Extra: why another screen sent the user here (shown above the passcode field). */
        const val EXTRA_REASON = "vault_reason"

        /**
         * Saved state: only the non-secret fact that the four-character recovery check was owed
         * when the process stopped. The one-time code itself is never persisted.
         */
        private const val KEY_CONFIRM_OWED = "vault_recovery_check_owed"

        private const val TAG = "VaultActivity"

        fun intent(context: Context, reason: String? = null): Intent =
            Intent(context, VaultActivity::class.java).apply {
                if (reason != null) putExtra(EXTRA_REASON, reason)
            }
    }

    private enum class UnlockMethod { PASSCODE, BIOMETRIC, RECOVERY }

    private lateinit var repo: ScanRepository
    private lateinit var store: VaultStore

    /** Key derivation and other CPU work: the real CPU pool unless a test installed a dispatcher. */
    private val cpuWork: kotlinx.coroutines.CoroutineDispatcher
        get() = workDispatcherOverride ?: Dispatchers.Default

    /** File and provider work: the real IO pool unless a test installed a dispatcher. */
    private val ioWork: kotlinx.coroutines.CoroutineDispatcher
        get() = workDispatcherOverride ?: Dispatchers.IO

    private lateinit var statsTitle: TextView
    private lateinit var statsBody: TextView
    private lateinit var banner: TextView
    private lateinit var statusLine: TextView
    private lateinit var filesHeader: LinearLayout
    private lateinit var addLink: TextView
    private lateinit var list: LinearLayout
    private lateinit var empty: LinearLayout
    private lateinit var lockedPlaceholder: LinearLayout
    private lateinit var setupButton: TextView
    private lateinit var unlockButton: TextView
    private lateinit var lockButton: android.widget.ImageButton
    private lateinit var recoveryButton: TextView
    private lateinit var backupButton: TextView

    private var promptShown = false
    private var shownUnlocked = false
    private var unlockMethod = UnlockMethod.PASSCODE
    private var unlockSheet: SwSheet? = null

    /** This instance's code-display or confirmation sheet (never retained across instances). */
    private var enrollmentSheet: SwSheet? = null
    private var attemptedUnlock = false
    private var autoPrompted = false
    private var fingerprintSetupAsked = false

    /** C02: one passcode/KDF job at a time, so a double tap never derives twice. */
    private var keyWorkBusy = false

    /** Why another screen sent the user here ("Unlock the Vault to save this password."). */
    private var reason: String? = null

    private val createBackup = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri -> if (uri != null) writeBackup(uri) }

    private val openBackup = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) readBackup(uri) }

    /**
     * Audit S1 (2026-11-18): the recovery code is never copied. A phone keyboard keeps its own
     * clipboard history and ignores the sensitive flag, so a clip can resurface minutes later;
     * the only safe escape is a file the user picks.
     *
     * The code is handed to the picker through [recoveryFlow]'s pending slot, which lives only in
     * memory and is retained across configuration changes (rotation). It is never written to a
     * Bundle, Intent extra, preference or any file other than the one the user picks.
     */
    private val saveRecoveryCode = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri -> handleRecoverySaveResult(uri) }

    /**
     * The one-time recovery-code flow's state. It lives only in memory (retained across a
     * configuration change through [onRetainCustomNonConfigurationInstance]) and is never written
     * to a Bundle, Intent extra, preference or file:
     *
     * - [pendingSave] waits for the system file picker the user opened;
     * - [code] is the one-time code on screen;
     * - [confirmCode] is the code whose four-character check is still owed;
     * - [migrateLegacy] is the protected action the check gates (moving old PIN files in).
     *
     * A real process death drops all of it, so the flow cannot be finished without the check.
     */
    private class RecoveryFlow {
        /**
         * The "Save as file" picker that is open: the code and the Vault it was enrolled for. A
         * result may only write while both still match (VAULT-F1).
         */
        var pendingSave: PendingSave? = null
        var pickerOutstanding = false
        var savedProof: PendingSave? = null
        var saveEpoch = 0
        var writingEpoch: Int? = null
        var code: String? = null
        var confirmCode: String? = null
        var replacement: VaultStore.RecoveryReplacement? = null
        var migrateLegacy: Boolean = false

        /** Identity of the Vault that showed this code (review: a stale check must not write). */
        var vaultIdentity: String? = null

        /** A rotation is closing the sheets; that is not an abandonment. */
        var recreating: Boolean = false

        /** Bumped for every new flow, so a sheet from an older instance is stale. */
        var generation: Int = 0

        /** The one protected action of this flow already ran (two Finish taps are one). */
        var dispatched: Boolean = false

        fun clearSecrets() {
            pendingSave = null
            savedProof = null
            saveEpoch++
            writingEpoch = null
            code = null
            confirmCode = null
            replacement = null
            vaultIdentity = null
            migrateLegacy = false
            dispatched = false
            generation++
        }
    }

    /** One picker save in flight, with the code and the Vault it is allowed to write for. */
    private class PendingSave(val code: String, val vaultIdentity: String?, val epoch: Int, val session: Long)

    private var recoveryFlow = RecoveryFlow()
    private var pickedRestore: File? = null

    override fun onRetainCustomNonConfigurationInstance(): Any {
        // Mark the flow as surviving a configuration change: the dismissal of its dialogs during
        // this destroy is not the user abandoning the step.
        recoveryFlow.recreating = true
        return recoveryFlow
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Rotation: keep the one-time code and the check it still owes. A Bundle is never used
        // for the code (it must not be persisted), so a process death correctly leaves nothing.
        val retained = lastCustomNonConfigurationInstance as? RecoveryFlow
        recoveryFlow = retained ?: RecoveryFlow()
        recoveryFlow.recreating = false
        val checkOwedBeforeRecreation = savedInstanceState?.getBoolean(KEY_CONFIRM_OWED) == true
        // Security audit: the Vault shows secrets (recovery code, passcodes, private file
        // names). FLAG_SECURE blocks screenshots/screen recording and blanks the recents card.
        com.scanwhirl.app.util.SecureView.apply(window)
        repo = ScanWhirlApp.from(this).repository
        store = storeOverride ?: VaultStore(this, repo)
        reason = intent?.getStringExtra(EXTRA_REASON)
        runCatching { store.recover() }

        val root = buildScreen()
        setContentView(root)
        root.applySystemBarsPadding()
        render()
        // The check must not disappear with the activity: a configuration change restores the
        // exact sheet; a real process death cannot, and the non-secret pending marker makes the
        // next open ask for a new code. Never show a retained code on a locked Vault (H3).
        val restored = restoreRecoveryFlow(
            wasOwed = checkOwedBeforeRecreation && retained == null && !store.isConfirmationPending()
        )
        if (!restored) maybePromptOnOpen()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // A flag only: whether the check is owed. Never the code, a passcode or a file name.
        outState.putBoolean(
            KEY_CONFIRM_OWED,
            recoveryFlow.code != null || recoveryFlow.confirmCode != null
        )
    }

    override fun onDestroy() {
        pickedRestore?.let { com.scanwhirl.app.util.BoundedCopy.release(it) }
        // Leaving the Vault screen (not a rotation) drops the in-memory one-time code at once.
        if (isFinishing) recoveryFlow.clearSecrets()
        super.onDestroy()
    }

    /**
     * H3: no retained code may outlive a lock. Clears the in-memory flow and closes the sheet
     * that could show it; enrollment after re-authentication starts from a NEW code.
     */
    private fun dropRetainedSecrets() {
        recoveryFlow.clearSecrets()
        enrollmentSheet?.dismiss()
        enrollmentSheet = null
    }

    /**
     * A closed enrollment sheet abandons the step unless the activity is merely being recreated
     * (then the new instance restores it). Clearing here lets the step be started again and
     * drops the prepared candidate, so it can never be committed later (review MUST-FIX 1).
     */
    private fun onEnrollmentSheetDismissed(displayCode: String? = null, confirmCode: String? = null) {
        if (recoveryFlow.recreating || isFinishing) return
        val abandoned = when {
            displayCode != null -> recoveryFlow.code == displayCode
            confirmCode != null -> recoveryFlow.confirmCode == confirmCode
            else -> false
        }
        if (abandoned) recoveryFlow.clearSecrets()
    }

    override fun onStart() {
        super.onStart()
        // VaultSession drops the key itself once the 2-minute background grace is over.
        if (shownUnlocked && !store.isUnlocked()) {
            store.lock() // also wipes the decrypted cache copies
            // H3: a relock drops the retained one-time code and closes its sheet, so a later
            // recreation can never paint a secret over a locked Vault.
            dropRetainedSecrets()
            unlockMethod = UnlockMethod.PASSCODE
            promptShown = false
            render()
            maybePromptOnOpen()
        }
    }

    // ------------------------------------------------------------------
    // Screen
    // ------------------------------------------------------------------

    private fun buildScreen(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = SwStyle.gradient(
                this@VaultActivity,
                0x1200F0FF,
                SwStyle.color(this@VaultActivity, R.color.rv_bg),
                radiusDp = 0f
            )
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val h = SwStyle.dp(this@VaultActivity, 18f)
            setPadding(h, 0, h, SwStyle.dp(this@VaultActivity, 40f))
        }
        scroll.addView(
            content,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        content.addView(appBar())
        content.addView(emblem())
        content.addView(statsCard())
        content.addView(actionRow())
        content.addView(bannerRow())
        content.addView(statusRow())
        content.addView(primaryRow())
        content.addView(filesHeaderRow())
        content.addView(emptyCard())
        content.addView(lockedCard())
        list = LinearLayout(this).apply {
            id = R.id.vaultList
            orientation = LinearLayout.VERTICAL
        }
        content.addView(list)
        return root
    }

    private fun appBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, SwStyle.dp(this@VaultActivity, 14f), 0, SwStyle.dp(this@VaultActivity, 4f))
        }
        bar.addView(
            SwStyle.text(this, 24f, SwStyle.color(this, R.color.text_hologram_hi), bold = true).apply {
                text = getString(R.string.vault_screen_title)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        lockButton = SwStyle.iconButton(
            this, R.drawable.ic_sym_lock, SwStyle.color(this, R.color.text_hologram_mid)
        ).apply {
            id = R.id.vaultLock
            // 48dp touch target (the kit glyph is 40dp); a11y audit, S2.
            layoutParams = LinearLayout.LayoutParams(
                SwStyle.dp(this@VaultActivity, 48f), SwStyle.dp(this@VaultActivity, 48f)
            )
            contentDescription = getString(R.string.vault_locked_desc)
            setOnClickListener {
                if (store.isUnlocked()) {
                    store.lock()
                    com.scanwhirl.app.ui.kit.SwHaptics.tick(findViewById(android.R.id.content))
                    com.scanwhirl.app.ui.kit.SwMotion.relockRing(lockButton, 0)
                    promptShown = false
                    render()
                    maybePromptOnOpen()
                } else {
                    maybePromptOnOpen()
                }
            }
        }
        bar.addView(lockButton)
        bar.addView(
            SwStyle.iconButton(
                this, R.drawable.ic_sym_more_vert, SwStyle.color(this, R.color.text_hologram_mid)
            ).apply {
                id = R.id.vaultMore
                layoutParams = LinearLayout.LayoutParams(
                    SwStyle.dp(this@VaultActivity, 48f), SwStyle.dp(this@VaultActivity, 48f)
                )
                contentDescription = getString(R.string.vault_more_desc)
                setOnClickListener { showMore() }
            }
        )
        return bar
    }

    private fun emblem(): View {
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, SwStyle.dp(this@VaultActivity, 148f)
            ).apply { topMargin = SwStyle.dp(this@VaultActivity, 14f) }
        }
        fun orbit(sizeDp: Float, alpha: Int) {
            frame.addView(
                View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(android.graphics.Color.TRANSPARENT)
                        setStroke(
                            SwStyle.dp(this@VaultActivity, 1f).coerceAtLeast(1),
                            SwStyle.color(this@VaultActivity, R.color.cyan_primary).let { c ->
                                android.graphics.Color.argb(alpha, (c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)
                            }
                        )
                    }
                },
                FrameLayout.LayoutParams(
                    SwStyle.dp(this@VaultActivity, sizeDp),
                    SwStyle.dp(this@VaultActivity, sizeDp)
                ).apply { gravity = Gravity.CENTER }
            )
        }
        orbit(130f, 0x33)
        orbit(190f, 0x22)
        orbit(260f, 0x14)

        val shield = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0x4000F0FF, 0x0A00F0FF)
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = SwStyle.dp(this@VaultActivity, 24f).toFloat()
                setStroke(
                    SwStyle.dp(this@VaultActivity, 1f).coerceAtLeast(1),
                    SwStyle.color(this@VaultActivity, R.color.sw_cyan_hair_strong)
                )
            }
        }
        shield.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_sym_shield_lock)
                imageTintList = ColorStateList.valueOf(SwStyle.color(this@VaultActivity, R.color.cyan_primary))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            FrameLayout.LayoutParams(
                SwStyle.dp(this@VaultActivity, 34f), SwStyle.dp(this@VaultActivity, 34f)
            ).apply { gravity = Gravity.CENTER }
        )
        frame.addView(
            shield,
            FrameLayout.LayoutParams(
                SwStyle.dp(this@VaultActivity, 60f), SwStyle.dp(this@VaultActivity, 60f)
            ).apply { gravity = Gravity.CENTER }
        )
        return frame
    }

    private fun statsCard(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = SwStyle.card(this@VaultActivity, 26f)
            val pad = SwStyle.dp(this@VaultActivity, 16f)
            setPadding(pad, pad, pad, pad)
        }
        statsTitle = SwStyle.text(this, 22f, SwStyle.color(this, R.color.text_hologram_hi), bold = true).apply {
            id = R.id.vaultStatsTitle
        }
        card.addView(statsTitle)
        statsBody = SwStyle.text(this, 12.5f, SwStyle.color(this, R.color.text_hologram_mid), bold = true).apply {
            id = R.id.vaultStatsBody
            setLineSpacing(0f, 1.3f)
        }
        card.addView(
            statsBody,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = SwStyle.dp(this@VaultActivity, 4f) }
        )
        return card
    }

    private fun actionRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(this@VaultActivity, 10f) }
        }
        recoveryButton = outlineButton(R.string.vault_recovery_button, R.drawable.ic_sym_key).apply {
            id = R.id.vaultRecoveryButton
            setOnClickListener { showRecoveryInfo() }
        }
        backupButton = outlineButton(R.string.vault_backup_button, R.drawable.ic_sw_backup).apply {
            id = R.id.vaultBackupButton
            setOnClickListener { startBackup() }
        }
        row.addView(recoveryButton, LinearLayout.LayoutParams(0, SwStyle.dp(this, 64f), 1f))
        row.addView(
            backupButton,
            LinearLayout.LayoutParams(0, SwStyle.dp(this, 64f), 1f).apply {
                marginStart = SwStyle.dp(this@VaultActivity, 10f)
            }
        )
        return row
    }

    private fun bannerRow(): View {
        banner = SwStyle.text(this, 13f, SwStyle.color(this, R.color.ok_green), bold = true).apply {
            id = R.id.vaultBanner
            background = SwStyle.rounded(
                this@VaultActivity,
                SwStyle.color(this@VaultActivity, R.color.ok_green_soft),
                radiusDp = 14f,
                stroke = SwStyle.color(this@VaultActivity, R.color.ok_green_hair)
            )
            setPadding(
                SwStyle.dp(this@VaultActivity, 14f), SwStyle.dp(this@VaultActivity, 10f),
                SwStyle.dp(this@VaultActivity, 14f), SwStyle.dp(this@VaultActivity, 10f)
            )
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_sym_fingerprint, 0, 0, 0)
            compoundDrawablePadding = SwStyle.dp(this@VaultActivity, 8f)
            compoundDrawableTintList = ColorStateList.valueOf(
                SwStyle.color(this@VaultActivity, R.color.ok_green)
            )
            isVisible = false
        }
        banner.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(this@VaultActivity, 12f) }
        return banner
    }

    /** "Still locked..." after a dismissed or failed attempt: the sheet never fails silently. */
    private fun statusRow(): View {
        statusLine = SwStyle.text(this, 13f, SwStyle.color(this, R.color.laser_danger), bold = true).apply {
            id = R.id.vaultStatus
            background = SwStyle.rounded(
                this@VaultActivity,
                SwStyle.color(this@VaultActivity, R.color.sw_cyan_soft),
                radiusDp = 14f,
                stroke = SwStyle.color(this@VaultActivity, R.color.laser_danger)
            )
            setPadding(
                SwStyle.dp(this@VaultActivity, 14f), SwStyle.dp(this@VaultActivity, 10f),
                SwStyle.dp(this@VaultActivity, 14f), SwStyle.dp(this@VaultActivity, 10f)
            )
            isVisible = false
        }
        statusLine.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(this@VaultActivity, 12f) }
        return statusLine
    }

    private fun primaryRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(this@VaultActivity, 12f) }
        }
        setupButton = primaryButton(R.string.vault_setup_button).apply {
            id = R.id.vaultSetupButton
            setOnClickListener { showSetup(migrateLegacy = false) }
        }
        unlockButton = primaryButton(R.string.vault_unlock_button).apply {
            id = R.id.vaultUnlockButton
            setOnClickListener { showUnlock() }
        }
        row.addView(setupButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, SwStyle.dp(this, 54f)))
        row.addView(
            unlockButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, SwStyle.dp(this@VaultActivity, 54f))
        )
        return row
    }

    private fun filesHeaderRow(): View {
        filesHeader = LinearLayout(this).apply {
            id = R.id.vaultFilesHeader
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(this@VaultActivity, 18f) }
        }
        filesHeader.addView(
            SwStyle.text(this, 16f, SwStyle.color(this, R.color.text_hologram_hi), bold = true).apply {
                text = getString(R.string.vault_private_files)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        addLink = SwStyle.text(this, 14f, SwStyle.color(this, R.color.cyan_primary), bold = true).apply {
            id = R.id.vaultAddFiles
            text = getString(R.string.vault_add_files)
            isClickable = true
            isFocusable = true
            setPadding(
                SwStyle.dp(this@VaultActivity, 8f), SwStyle.dp(this@VaultActivity, 6f),
                SwStyle.dp(this@VaultActivity, 2f), SwStyle.dp(this@VaultActivity, 6f)
            )
            setOnClickListener { showAddFiles() }
        }
        filesHeader.addView(addLink)
        return filesHeader
    }

    private fun emptyCard(): View {
        empty = LinearLayout(this).apply {
            id = R.id.vaultEmpty
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = SwStyle.card(this@VaultActivity, 18f)
            val pad = SwStyle.dp(this@VaultActivity, 22f)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(this@VaultActivity, 10f) }
        }
        empty.addView(
            com.scanwhirl.app.ui.kit.SwMotion.brandArt(this),
            LinearLayout.LayoutParams(SwStyle.dp(this, 64f), SwStyle.dp(this, 64f))
        )
        empty.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_sym_encrypted)
                imageTintList = ColorStateList.valueOf(SwStyle.color(this@VaultActivity, R.color.text_hologram_dim))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(SwStyle.dp(this, 44f), SwStyle.dp(this, 44f))
        )
        empty.addView(
            SwStyle.text(this, 16f, SwStyle.color(this, R.color.text_hologram_hi), bold = true).apply {
                text = getString(R.string.vault_no_files_title)
                gravity = Gravity.CENTER
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = SwStyle.dp(this@VaultActivity, 10f) }
        )
        empty.addView(
            SwStyle.text(this, 13f, SwStyle.color(this, R.color.text_hologram_mid)).apply {
                text = getString(R.string.vault_empty_body)
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.3f)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = SwStyle.dp(this@VaultActivity, 5f) }
        )
        return empty
    }

    /** While locked, "Private files" says what is there instead of showing empty space. */
    private fun lockedCard(): View {
        lockedPlaceholder = LinearLayout(this).apply {
            id = R.id.vaultLockedPlaceholder
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SwStyle.card(this@VaultActivity, 16f)
            val pad = SwStyle.dp(this@VaultActivity, 14f)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(this@VaultActivity, 10f) }
            isVisible = false
        }
        lockedPlaceholder.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_sym_lock)
                imageTintList = ColorStateList.valueOf(SwStyle.color(this@VaultActivity, R.color.text_hologram_dim))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(SwStyle.dp(this, 20f), SwStyle.dp(this, 20f))
        )
        lockedPlaceholder.addView(
            SwStyle.text(this, 14f, SwStyle.color(this, R.color.text_hologram_mid)).apply {
                text = getString(R.string.vault_locked_placeholder)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = SwStyle.dp(this@VaultActivity, 10f) }
        )
        return lockedPlaceholder
    }

    private fun outlineButton(textRes: Int, icon: Int): TextView =
        SwStyle.text(this, 14f, SwStyle.color(this, R.color.text_hologram_hi), bold = true).apply {
            text = getString(textRes)
            gravity = Gravity.CENTER
            background = SwStyle.rounded(
                this@VaultActivity,
                SwStyle.color(this@VaultActivity, R.color.sw_cyan_soft),
                radiusDp = 14f,
                stroke = SwStyle.color(this@VaultActivity, R.color.sw_cyan_hair_strong)
            )
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, icon, 0, 0)
            compoundDrawablePadding = SwStyle.dp(this@VaultActivity, 2f)
            compoundDrawableTintList = ColorStateList.valueOf(
                SwStyle.color(this@VaultActivity, R.color.cyan_primary)
            )
            // Two of these share a 360dp row: a side-by-side 24dp icon plus label would elide
            // the label at large font scales (owner saw the icon escaping the button), so the
            // icon sits above the label and the label keeps the full button width on one line.
            includeFontPadding = false
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(
                SwStyle.dp(this@VaultActivity, 4f), 0,
                SwStyle.dp(this@VaultActivity, 4f), 0
            )
            // The label must fit on one line in half of a 360dp row. Autosize alone did not
            // shrink far enough at font scale 2.0 (the a11y audit still saw 5 characters
            // elided), so the size steps down with the system scale.
            textSize = when {
                resources.configuration.fontScale >= 1.8f -> 9f
                resources.configuration.fontScale >= 1.25f -> 11.5f
                else -> 14f
            }
            isClickable = true
            isFocusable = true
        }

    private fun primaryButton(textRes: Int): TextView =
        SwStyle.text(this, 15f, SwStyle.color(this, R.color.sw_disc_ink), bold = true).apply {
            text = getString(textRes)
            gravity = Gravity.CENTER
            background = SwStyle.rounded(
                this@VaultActivity, SwStyle.color(this@VaultActivity, R.color.cyan_primary), radiusDp = 16f
            )
            isClickable = true
            isFocusable = true
        }

    // ------------------------------------------------------------------
    // State
    // ------------------------------------------------------------------

    private fun render() {
        val setUp = store.isSetUp()
        val unlocked = store.isUnlocked()
        // H1: a set-up Vault whose one-time code has not been confirmed is not usable yet.
        val pending = setUp && unlocked && store.isConfirmationPending()
        // While an unlock/relock prompt is on screen the lock button has nothing to do; hiding it
        // beats a visible no-op (dead-button audit).
        lockButton.isVisible = !promptShown
        shownUnlocked = unlocked
        val entries = if (unlocked) runCatching { store.listEntries() }.getOrDefault(emptyList()) else emptyList()

        statsTitle.text = when {
            !setUp -> getString(R.string.vault_not_setup_title)
            !unlocked -> getString(R.string.vault_locked_title)
            else -> resources.getQuantityString(
                R.plurals.vault_documents_protected, entries.size, entries.size
            )
        }
        statsBody.text = when {
            !setUp -> getString(R.string.vault_not_setup_body)
            !unlocked -> getString(R.string.vault_locked_body)
            else -> getString(R.string.vault_stats_body)
        }
        banner.isVisible = setUp && unlocked
        banner.text = when {
            pending -> getString(R.string.vault_pending_note)
            unlockMethod == UnlockMethod.BIOMETRIC -> getString(R.string.vault_banner_fingerprint)
            unlockMethod == UnlockMethod.RECOVERY -> getString(R.string.vault_banner_recovery)
            else -> getString(R.string.vault_banner_passcode)
        }
        statusLine.isVisible = setUp && !unlocked && attemptedUnlock
        statusLine.text = getString(R.string.vault_still_locked)
        setupButton.isVisible = !setUp
        unlockButton.isVisible = setUp && !unlocked
        filesHeader.isVisible = setUp
        // Normal actions wait for the four-character check.
        addLink.isVisible = unlocked && !pending
        lockedPlaceholder.isVisible = setUp && !unlocked
        list.isVisible = unlocked && entries.isNotEmpty()
        empty.isVisible = unlocked && entries.isEmpty()
        recoveryButton.isEnabled = setUp
        backupButton.isEnabled = setUp && !pending
        recoveryButton.alpha = if (setUp) 1f else 0.5f
        backupButton.alpha = if (setUp && !pending) 1f else 0.5f
        paintEntries(entries, pending)
    }

    private fun paintEntries(entries: List<VaultStore.Entry>, pending: Boolean) {
        list.removeAllViews()
        entries.forEach { entry ->
            val card = VaultCard(this)
            val date = SimpleDateFormat("d MMM", AppLocale.of(this)).format(Date(entry.addedAt))
            val meta = if (entry.pageCount > 0) {
                getString(
                    R.string.vault_entry_meta,
                    resources.getQuantityString(R.plurals.vault_pages, entry.pageCount, entry.pageCount),
                    Formatter.formatShortFileSize(this, entry.sizeBytes),
                    date
                )
            } else {
                getString(
                    R.string.vault_entry_meta_files,
                    resources.getQuantityString(R.plurals.vault_file_count, entry.fileCount, entry.fileCount),
                    date
                )
            }
            card.bind(
                entry,
                meta,
                onOpen = {
                    if (pending) showPendingNotice() else openEntry(entry)
                },
                onMore = {
                    if (pending) showPendingNotice() else showEntryActions(entry)
                }
            )
            list.addView(
                card,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = SwStyle.dp(this@VaultActivity, 10f) }
            )
        }
    }

    private fun maybePromptOnOpen() {
        if (promptShown) return
        promptShown = true
        render()
        when {
            !store.isSetUp() && store.hasLegacyPin() -> showLegacyPin()
            !store.isSetUp() -> showSetup(migrateLegacy = false)
            !store.isUnlocked() -> showUnlock()
            // H1: the setup is not finished. Ask for a new code now (never a dead end).
            store.isConfirmationPending() -> startRecoveryEnrollment(recoveryFlow.migrateLegacy)
        }
    }

    /** H1: what a tapped, still-blocked action says instead of doing nothing. */
    private fun showPendingNotice() {
        showError(getString(R.string.vault_pending_note)) {
            if (store.isUnlocked()) startRecoveryEnrollment(recoveryFlow.migrateLegacy) else showUnlock()
        }
    }

    /**
     * Starts (or restarts) the one-time recovery-code flow: seal a NEW code, show it, then ask
     * for its first four characters and write it only after they match (H2). The code is never
     * shown or prepared while the Vault is locked (H3).
     */
    private fun startRecoveryEnrollment(migrateLegacy: Boolean, attempt: Int = 0) {
        if (!store.isUnlocked()) {
            showUnlock()
            return
        }
        if (recoveryFlow.code != null || recoveryFlow.confirmCode != null) return
        if (keyWorkBusy) {
            // One KDF job at a time: an unlock that just finished still owns the slot. Retry on
            // the next main-loop turn instead of silently dropping the enrollment (dead end).
            if (attempt < 20) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (!isFinishing && !isDestroyed) startRecoveryEnrollment(migrateLegacy, attempt + 1)
                }
            }
            return
        }
        keyWorkOffMain(lockButton) {
            val replacement = withContext(cpuWork) { store.prepareRecoveryCode() }
            recoveryFlow.replacement = replacement
            showRecoveryCode(replacement.code, migrateLegacy)
        }
    }

    /**
     * Puts the one-time recovery-code flow back after a recreation, so the four-character check
     * cannot be skipped by turning the phone. The code lives only in memory:
     *
     * - a configuration change on an UNLOCKED Vault restores the exact sheet;
     * - a locked Vault (H3) never redisplays a retained code: it is dropped, and the non-secret
     *   pending marker makes the next authenticated open ask for a NEW code;
     * - after a real process death there is nothing to check against ([wasOwed]), so the marker
     *   (or the note below) asks for a new code instead of pretending the check passed.
     *
     * Returns true when a sheet was restored (the open prompt must then not run).
     */
    private fun restoreRecoveryFlow(wasOwed: Boolean): Boolean {
        if (!store.isSetUp()) return false
        if (!store.isUnlocked()) {
            dropRetainedSecrets()
            return false
        }
        val confirm = recoveryFlow.confirmCode
        val code = recoveryFlow.code
        return when {
            confirm != null -> {
                promptShown = true
                showConfirmRecovery(confirm, recoveryFlow.migrateLegacy)
                true
            }
            code != null -> {
                promptShown = true
                showRecoveryCode(code, recoveryFlow.migrateLegacy)
                true
            }
            wasOwed -> {
                promptShown = true
                offerNewRecoveryCode()
                true
            }
            else -> false
        }
    }

    /**
     * The check was owed when the process died (no pending marker to carry it, e.g. an older
     * build). Nothing can be verified, so the flow is not treated as finished: a new code is
     * offered (or the user is told to unlock first).
     */
    private fun offerNewRecoveryCode() {
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.vault_new_recovery_title)
            .setMessage(R.string.vault_new_recovery_note)
            .setSecondary(R.string.vault_not_now)
            .build()
        if (store.isUnlocked()) {
            sheet.setPrimary(R.string.vault_recovery_make_new) {
                startRecoveryEnrollment(recoveryFlow.migrateLegacy)
            }
        } else {
            sheet.setPrimary(R.string.sheet_got_it)
        }
        sheet.secure().show()
    }

    // ------------------------------------------------------------------
    // Setup and recovery
    // ------------------------------------------------------------------

    private fun showSetup(migrateLegacy: Boolean) {
        if (store.isSetUp()) return
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pass = passcodeField(R.string.vault_passcode_hint, R.id.vaultPasscodeInput)
        val confirm = passcodeField(R.string.vault_passcode_confirm_hint, R.id.vaultPasscodeConfirm)
        content.addView(pass)
        content.addView(
            confirm,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = SwStyle.dp(this@VaultActivity, 10f) }
        )
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.vault_setup_sheet_title)
            .setMessage(R.string.vault_setup_note)
            .setContent(content)
            .setSecondary(R.string.vault_cancel)
            .build()
        // It accepts the new passcode: this dialog has its own window, so the activity's
        // FLAG_SECURE does not cover it.
        sheet.secure()
        sheet.setPrimary(R.string.vault_setup_primary)
        sheet.keepOpenOnPrimary()
        sheet.primaryButton.setOnClickListener {
            val code = pass.text()
            val again = confirm.text()
            pass.setError(null)
            confirm.setError(null)
            when {
                code.length < VaultStore.MIN_PASSCODE_LENGTH || !code.all { it.isDigit() } ->
                    pass.setError(getString(R.string.vault_passcode_short))
                code != again -> confirm.setError(getString(R.string.vault_passcode_mismatch))
                else -> keyWorkOffMain(sheet.primaryButton) {
                    // setup() seals the SAME key under the passcode and the recovery code with two
                    // different salts/secrets, so two derivations are inherent; both now run off main.
                    val setup = try {
                        withContext(cpuWork) { store.setup(code) }
                    } catch (e: Exception) {
                        // The write can finish in another instance (rotation/death mid-setup):
                        // do not dead-end on a confusing "already set up" field error.
                        if (store.isSetUp()) {
                            sheet.dismiss()
                            promptShown = false
                            maybePromptOnOpen()
                            return@keyWorkOffMain
                        }
                        pass.setError(e.message ?: getString(R.string.vault_passcode_short))
                        return@keyWorkOffMain
                    }
                    sheet.dismiss()
                    unlockMethod = UnlockMethod.PASSCODE
                    // setup() wrote the wrap itself; the check below clears the pending marker.
                    recoveryFlow.replacement = null
                    render()
                    showRecoveryCode(setup.recoveryCode, migrateLegacy)
                }
            }
        }
        sheet.show()
        sheet.view.applySystemBarsPadding(top = false)
        // No auto-focus: opening the keyboard on this two-field sheet hid the primary button.
    }

    private fun showRecoveryCode(code: String, migrateLegacy: Boolean) {
        // H3: a code is never painted on a locked Vault, including a retained one.
        if (!store.isUnlocked()) {
            dropRetainedSecrets()
            showUnlock()
            return
        }
        // S3 (1.3.1): a retained code belongs to the Vault it was made for. If the Vault changed
        // underneath it (restore, re-create), never re-bind this old code to the new Vault: the
        // user could save a recovery file that does not open their Vault. Drop it; the owner
        // starts the recovery step again for the current Vault.
        if (recoveryFlow.code == code && recoveryFlow.vaultIdentity != null &&
            recoveryFlow.vaultIdentity != store.vaultIdentity()
        ) {
            dropRetainedSecrets()
            showError(getString(R.string.vault_code_stale))
            return
        }
        // The flow is retained in memory so a rotation brings this exact sheet (and the check it
        // leads to) back; nothing about it is saved to disk. A new flow invalidates older sheets.
        if (recoveryFlow.code != code || recoveryFlow.vaultIdentity != store.vaultIdentity()) {
            recoveryFlow.saveEpoch++
            recoveryFlow.savedProof = null
            recoveryFlow.pendingSave = null
            recoveryFlow.writingEpoch = null
        }
        recoveryFlow.generation++
        recoveryFlow.code = code
        recoveryFlow.confirmCode = null
        recoveryFlow.migrateLegacy = migrateLegacy
        recoveryFlow.vaultIdentity = store.vaultIdentity()
        recoveryFlow.dispatched = false
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val codeView = SwStyle.text(
            this, 20f, SwStyle.color(this, R.color.cyan_primary), bold = true, letterSpacing = 0.06f
        ).apply {
            id = R.id.vaultRecoveryCode
            text = VaultCrypto.formatRecoveryCode(code)
            gravity = Gravity.CENTER
            background = SwStyle.rounded(
                this@VaultActivity,
                SwStyle.color(this@VaultActivity, R.color.void_nebula),
                radiusDp = 14f,
                stroke = SwStyle.color(this@VaultActivity, R.color.sw_field_border)
            )
            setPadding(
                SwStyle.dp(this@VaultActivity, 10f), SwStyle.dp(this@VaultActivity, 14f),
                SwStyle.dp(this@VaultActivity, 10f), SwStyle.dp(this@VaultActivity, 14f)
            )
            typeface = android.graphics.Typeface.create("monospace", android.graphics.Typeface.BOLD)
        }
        content.addView(codeView)
        val warning = SwStyle.text(this, 12f, SwStyle.color(this, R.color.laser_danger), bold = true).apply {
            text = getString(R.string.vault_recovery_copy_warning)
        }
        content.addView(
            warning,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = SwStyle.dp(this@VaultActivity, 8f) }
        )
        val save = SwStyle.text(this, 14f, SwStyle.color(this, R.color.rv_accent), bold = true).apply {
            // The old "Copy code" control lived here; the id is reused so the screen keeps one
            // obvious save action (audit S1). 48 dp + focusable like optionRow() (critic D8).
            id = R.id.vaultRecoveryCopy
            text = getString(R.string.vault_recovery_save_file)
            contentDescription = text
            gravity = Gravity.CENTER
            isClickable = true
            minimumHeight = SwStyle.dp(this@VaultActivity, 48f)
            SwStyle.asButton(this)
            setOnClickListener { startSaveRecoveryCode(code) }
        }
        content.addView(save)
        content.addView(
            SwStyle.text(this, 13f, SwStyle.color(this, R.color.text_hologram_mid), metadata = true).apply {
                text = getString(R.string.vault_recovery_once)
                setLineSpacing(0f, 1.3f)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = SwStyle.dp(this@VaultActivity, 10f) }
        )
        // UX5-7: consequence -> code -> Save as file -> proof step. Every credential, recovery
        // and backup-sharing warning above stays before the "I saved it" consent.
        content.addView(
            SwStyle.text(this, 13f, SwStyle.color(this, R.color.text_hologram_mid), metadata = true).apply {
                id = R.id.uxL5VaultRecoveryProof
                text = getString(R.string.ux130_l5_vault_recovery_proof)
                setLineSpacing(0f, 1.3f)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = SwStyle.dp(this@VaultActivity, 10f) }
        )

        val sheet = SwSheet.builder(this)
            .setTitle(R.string.vault_recovery_sheet_title)
            .setMessage(R.string.ux130_l5_vault_recovery_summary)
            .setContent(content)
            .build()
        // The recovery code sits in this dialog's own window: it needs FLAG_SECURE too, the
        // activity window's flag does not cover a separate dialog window.
        sheet.secure()
        sheet.setPrimaryStayOpen(R.string.vault_recovery_saved) {
            if (!hasRecoverySaveProof(code)) return@setPrimaryStayOpen
            showConfirmRecovery(code, migrateLegacy)
            sheet.dismiss()
        }
        sheet.primaryButton.isEnabled = hasRecoverySaveProof(code)
        sheet.primaryButton.alpha = if (sheet.primaryButton.isEnabled) 1f else 0.45f
        // A dismissal (X, Back) abandons the step; a rotation keeps it for the new instance.
        sheet.setOnDismissListener { onEnrollmentSheetDismissed(displayCode = code) }
        enrollmentSheet = sheet
        sheet.show()
        sheet.view.applySystemBarsPadding(top = false)
    }

    private fun showConfirmRecovery(code: String, migrateLegacy: Boolean) {
        if (!store.isUnlocked()) {
            dropRetainedSecrets()
            showUnlock()
            return
        }
        // Never saved: back to the code sheet so the file can be saved first. A proof that exists
        // but went stale (restore, re-unlock, new code) must NOT re-show this code for another
        // Vault: the check below shows, and its Finish refuses it as stale (MUST-FIX 1 + S3).
        if (recoveryFlow.savedProof == null) {
            showRecoveryCode(code, migrateLegacy)
            return
        }
        // The check is owed from here on: a rotation restores this sheet instead of dropping it,
        // and the protected action below runs only from a correct entry.
        recoveryFlow.generation++
        val generation = recoveryFlow.generation
        recoveryFlow.code = null
        recoveryFlow.confirmCode = code
        recoveryFlow.migrateLegacy = migrateLegacy
        recoveryFlow.dispatched = false
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val field = codeField(R.string.vault_confirm_hint, R.id.vaultRecoveryInput, maxLength = 4)
        content.addView(field)
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.vault_confirm_title)
            .setMessage(R.string.vault_confirm_note)
            .setContent(content)
            .build()
        sheet.secure()
        sheet.setPrimary(R.string.vault_finish)
        sheet.keepOpenOnPrimary()
        sheet.primaryButton.setOnClickListener {
            // H1: one dispatch, bound to this flow. A sheet left over from a destroyed
            // activity (stale generation) and a second Finish tap do nothing.
            if (generation != recoveryFlow.generation || recoveryFlow.dispatched) return@setOnClickListener
            val typed = VaultCrypto.normalizeRecoveryCode(field.text())
            if (typed != VaultCrypto.normalizeRecoveryCode(code).take(4)) {
                field.setError(getString(R.string.vault_confirm_wrong))
                return@setOnClickListener
            }
            field.setError(null)
            // MUST-FIX 1: the check belongs to the Vault that showed the code. A restore or a
            // re-create in the meantime makes this confirmation stale: it must not write.
            if (store.vaultIdentity() != recoveryFlow.vaultIdentity) {
                dropRetainedSecrets()
                sheet.dismiss()
                showError(getString(R.string.vault_code_stale))
                return@setOnClickListener
            }
            if (!hasRecoverySaveProof(code)) {
                dropRetainedSecrets()
                sheet.dismiss()
                showError(getString(R.string.vault_code_stale))
                return@setOnClickListener
            }
            // Capture the validated candidate now, not inside the worker: the flow can be
            // invalidated while the key work runs.
            val candidate = recoveryFlow.replacement
            recoveryFlow.dispatched = true
            // H2: the replacement wrap is written only now, after the check, and atomically.
            // The pending marker is cleared only after that write succeeded.
            val proof = recoveryFlow.savedProof
            keyWorkOffMain(sheet.primaryButton) {
                val error = runCatching {
                    withContext(cpuWork) {
                        // S3: re-check the save proof at the commit boundary, so a relock or a
                        // changed Vault between the tap and this worker cannot complete setup.
                        // (Narrows, but does not fully close, the window: full store/session
                        // serialisation is a follow-up outside 1.3.1.)
                        if (proof == null || !store.isUnlocked() ||
                            proof.session != VaultSession.sessionIdentity() ||
                            proof.vaultIdentity == null || proof.vaultIdentity != store.vaultIdentity()
                        ) throw VaultStaleReplacementException()
                        candidate?.let { store.commitRecoveryCode(it) }
                        store.markConfirmationPassed()
                    }
                }.exceptionOrNull()
                if (error != null) {
                    recoveryFlow.dispatched = false
                    if (error is VaultStaleReplacementException || error is VaultLockedException) {
                        dropRetainedSecrets()
                        sheet.dismiss()
                        showError(getString(R.string.vault_code_stale))
                    } else {
                        field.setError(getString(R.string.vault_finish_failed))
                    }
                    return@keyWorkOffMain
                }
                recoveryFlow.replacement = null
                recoveryFlow.savedProof = null
                recoveryFlow.confirmCode = null
                recoveryFlow.vaultIdentity = null
                recoveryFlow.migrateLegacy = false
                sheet.dismiss()
                enrollmentSheet = null
                render()
                if (migrateLegacy) migrateLegacyAsync() else offerFingerprintSetup()
            }
        }
        enrollmentSheet = sheet
        sheet.setOnDismissListener { onEnrollmentSheetDismissed(confirmCode = code) }
        sheet.show()
        sheet.view.applySystemBarsPadding(top = false)
        field.editText.requestFocus()
    }

    private fun showLegacyPin(migrateOnly: Boolean = false) {
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pin = passcodeField(R.string.vault_legacy_pin_hint, R.id.vaultLegacyPin, maxLength = 4)
        content.addView(pin)
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.vault_legacy_title)
            .setMessage(R.string.vault_legacy_note)
            .setContent(content)
            .build()
        // It accepts the old 4-digit PIN: a secret on this dialog's own window.
        sheet.secure()
        if (!migrateOnly) {
            sheet.setSecondary(R.string.vault_legacy_skip) { showSetup(migrateLegacy = false) }
        } else {
            sheet.setSecondary(R.string.vault_cancel)
        }
        sheet.bindCredentialSubmit(
            this, pin.editText, R.string.vault_legacy_continue,
            dispatcher = cpuWork,
            read = { pin.text().trim() },
            work = { Prefs.prepareVaultPinCheck(this, it) }
        ) { checked ->
            if (checked == null || !Prefs.acceptVaultPinCheck(this, checked)) {
                pin.setError(getString(R.string.vault_legacy_wrong))
                return@bindCredentialSubmit
            }
            pin.setError(null)
            sheet.dismiss()
            if (migrateOnly) migrateLegacyAsync() else showSetup(migrateLegacy = true)
        }
        sheet.show()
        sheet.view.applySystemBarsPadding(top = false)
        pin.editText.requestFocus()
    }

    private fun migrateLegacyAsync() {
        lifecycleScope.launch {
            try {
                val moved = withContext(ioWork) { store.migrateLegacyVault() }
                render()
                offerFingerprintSetup()
                if (moved > 0) Toast.makeText(
                    this@VaultActivity,
                    getString(R.string.vault_legacy_migrated, moved),
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                render()
                showError(getString(R.string.vault_add_failed, e.message ?: ""))
            }
        }
    }

    // ------------------------------------------------------------------
    // Unlock
    // ------------------------------------------------------------------

    private fun showUnlock() {
        if (!store.isSetUp() || store.isUnlocked()) return
        unlockSheet?.dismiss()
        val offered = fingerprintOffered()
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pass = passcodeField(R.string.vault_passcode_hint_generic, R.id.vaultUnlockPasscode)
        pass.errorView.id = R.id.vaultUnlockError
        pass.editText.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        content.addView(pass)
        val recoveryLink = SwStyle.text(
            this, 14f, SwStyle.color(this, R.color.rv_accent), bold = true, metadata = true
        ).apply {
            id = R.id.vaultUseRecovery
            text = getString(R.string.ux130_l5_vault_use_recovery)
            contentDescription = text
            gravity = Gravity.CENTER
            isClickable = true
            // UX5-4: the only way back from a forgotten passcode is a real 48dp Button.
            minimumHeight = SwStyle.dp(this@VaultActivity, 48f)
            SwStyle.asButton(this)
        }
        content.addView(recoveryLink)

        val sheet = SwSheet.builder(this)
            .setTitle(R.string.vault_unlock_sheet_title)
            .setMessage(
                reason ?: getString(
                    if (offered) R.string.vault_unlock_note_fingerprint else R.string.vault_unlock_note_passcode
                )
            )
            .setContent(content)
            .build()
        // It accepts the Vault passcode: secure this dialog's own window.
        sheet.secure()
        recoveryLink.setOnClickListener {
            sheet.dismiss()
            showRecoveryUnlock()
        }
        if (offered) {
            sheet.setSecondary(R.string.vault_use_fingerprint) { startFingerprintUnlock() }
            sheet.secondaryButton.setCompoundDrawablesRelativeWithIntrinsicBounds(
                R.drawable.ic_sym_fingerprint, 0, 0, 0
            )
            sheet.secondaryButton.compoundDrawablePadding = SwStyle.dp(this@VaultActivity, 8f)
            sheet.secondaryButton.compoundDrawableTintList =
                ColorStateList.valueOf(SwStyle.color(this@VaultActivity, R.color.cyan_primary))
        }
        sheet.setPrimary(R.string.vault_unlock_primary)
        sheet.keepOpenOnPrimary()
        val attempt = { onPasscodeEntered(sheet, pass) }
        sheet.primaryButton.setOnClickListener { attempt() }
        pass.editText.setOnEditorActionListener { _, _, _ ->
            attempt()
            true
        }
        sheet.show()
        sheet.view.applySystemBarsPadding(top = false)
        unlockSheet = sheet
        pass.editText.requestFocus()
        if (offered && !autoPrompted) {
            autoPrompted = true
            startFingerprintUnlock(auto = true)
        }
    }

    /** The one place a passcode is checked: a failure is always visible, never a silent close. */
    private fun onPasscodeEntered(sheet: SwSheet, pass: PasswordField) {
        attemptedUnlock = true
        val typed = pass.text()
        keyWorkOffMain(sheet.primaryButton) {
            val result = withContext(cpuWork) { store.unlockWithPasscode(typed) }
            if (result.ok) {
                pass.setError(null)
                com.scanwhirl.app.ui.kit.SwHaptics.confirm(pass)
                unlockMethod = UnlockMethod.PASSCODE
                sheet.dismiss()
                unlockSheet = null
                render()
                com.scanwhirl.app.ui.kit.SwMotion.relockRing(lockButton)
                afterAuthenticated()
                return@keyWorkOffMain
            }
            render()
            if (result.pauseMillis > 0) {
                pass.setError(
                    getString(R.string.vault_unlock_pause, (result.pauseMillis + 999) / 1000)
                )
            } else {
                pass.setError(
                    resources.getQuantityString(
                        R.plurals.vault_unlock_wrong_left, result.triesLeft, result.triesLeft
                    )
                )
            }
        }
    }

    /** After a successful unlock: finish the pending setup first, then anything optional. */
    private fun afterAuthenticated() {
        // The unlock's key work is still running (one KDF job at a time); the enrollment retries
        // on the next main-loop turn instead of being dropped by that guard.
        if (store.isConfirmationPending()) startRecoveryEnrollment(recoveryFlow.migrateLegacy)
        else offerFingerprintSetup()
    }

    /**
     * C02: PBKDF2 (310 000 iterations) runs on a background thread. The sheet's primary is disabled
     * while it runs and the kit progress sheet explains the wait; [block] resumes on main.
     */
    private fun keyWorkOffMain(button: android.view.View, block: suspend () -> Unit) {
        if (keyWorkBusy) return
        keyWorkBusy = true
        button.isEnabled = false
        val progress = com.scanwhirl.app.ui.kit.SwProgress.show(
            this, getString(R.string.crash_vault_working)
        )
        lifecycleScope.launch {
            try {
                block()
            } finally {
                keyWorkBusy = false
                button.isEnabled = true
                progress.dismiss()
            }
        }
    }

    private fun showRecoveryUnlock() {
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val field = codeField(R.string.vault_recovery_hint, R.id.vaultRestoreCode, maxLength = 40)
        content.addView(field)
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.vault_recovery_unlock_title)
            .setMessage(R.string.vault_recovery_unlock_note)
            .setContent(content)
            .build()
        // It accepts the recovery code: secure this dialog's own window.
        sheet.secure()
        sheet.setPrimary(R.string.vault_unlock_primary)
        sheet.keepOpenOnPrimary()
        sheet.primaryButton.setOnClickListener {
            val typed = field.text()
            keyWorkOffMain(sheet.primaryButton) {
                val ok = withContext(cpuWork) { store.unlockWithRecovery(typed) }
                if (ok) {
                    field.setError(null)
                    unlockMethod = UnlockMethod.RECOVERY
                    sheet.dismiss()
                    render()
                    afterAuthenticated()
                } else {
                    field.setError(getString(R.string.vault_recovery_wrong))
                }
            }
        }
        sheet.show()
        sheet.view.applySystemBarsPadding(top = false)
        field.editText.requestFocus()
    }

    /** The machine's answer for BIOMETRIC_STRONG (override-aware, so tests need no sensor). */
    private fun canAuthenticateStatus(): Int {
        biometricStatusOverride?.let { return it }
        if (Build.VERSION.SDK_INT < VaultUnlockPolicy.MIN_API) {
            return BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED
        }
        return try {
            BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        } catch (e: Exception) {
            BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED
        }
    }

    /** The hardware can prompt at all: the fingerprint is worth offering or setting up. */
    private fun biometricHardwareReady(): Boolean =
        Build.VERSION.SDK_INT >= VaultUnlockPolicy.MIN_API &&
            canAuthenticateStatus() == BiometricManager.BIOMETRIC_SUCCESS

    /**
     * The fingerprint path is offered only when the platform can run the AndroidX prompt, this
     * phone has a valid auth-bound Keystore key, and `BIOMETRIC_STRONG` is enrollable/ready.
     * Otherwise the passcode sheet is the whole (working) offer.
     */
    private fun fingerprintOffered(): Boolean = VaultUnlockPolicy.fingerprintOffered(
        apiLevel = Build.VERSION.SDK_INT,
        haveKeystoreKey = store.canUseBiometric(),
        canAuthenticate = canAuthenticateStatus()
    )

    /**
     * Shows the AndroidX `BiometricPrompt` with a CryptoObject wrapping the auth-bound Keystore
     * cipher, so the vault key is unwrapped only by a successful BIOMETRIC_STRONG authentication.
     * [auto] marks the prompt that starts with the sheet: cancelling it stays silent, while a
     * failure from the "Use fingerprint" button is explained.
     * DEVICE-UNPROVEN (Robolectric has no biometric hardware); tests drive [fingerprintStarter].
     */
    private fun startFingerprintUnlock(auto: Boolean = false) {
        val challenge = try {
            store.beginBiometricUnlock()
        } catch (e: VaultKeyInvalidatedException) {
            showError(getString(R.string.vault_fingerprint_reset))
            return
        } catch (e: Exception) {
            if (!auto) showError(getString(R.string.vault_fingerprint_unavailable))
            return
        }
        val starter = fingerprintStarter
        if (starter != null) {
            if (starter(challenge)) {
                onFingerprintAuthenticated(challenge)
            } else if (!auto) {
                showFingerprintFailed()
            }
            return
        }
        val cipher = challenge.cipher
        if (cipher == null || Build.VERSION.SDK_INT < VaultUnlockPolicy.MIN_API) {
            if (!auto) showFingerprintFailed()
            return
        }
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    when (errorCode) {
                        // "Use passcode" / a cancelled prompt: the passcode sheet is already up.
                        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                        BiometricPrompt.ERROR_USER_CANCELED,
                        BiometricPrompt.ERROR_CANCELED,
                        BiometricPrompt.ERROR_TIMEOUT -> Unit
                        BiometricPrompt.ERROR_LOCKOUT,
                        BiometricPrompt.ERROR_LOCKOUT_PERMANENT ->
                            showError(getString(R.string.vault_fingerprint_locked))
                        else -> if (!auto) showError(errString.toString())
                    }
                }

                override fun onAuthenticationFailed() {
                    // A single non-matching finger: the system keeps the prompt open.
                }

                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onFingerprintAuthenticated(challenge)
                }
            }
        )
        try {
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle(getString(R.string.vault_unlock_sheet_title))
                    .setSubtitle(
                        getString(
                            if (fingerprintOffered()) R.string.vault_unlock_note_fingerprint
                            else R.string.vault_unlock_note_passcode
                        )
                    )
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    .setNegativeButtonText(getString(R.string.vault_use_passcode))
                    .setConfirmationRequired(false)
                    .build(),
                BiometricPrompt.CryptoObject(cipher)
            )
        } catch (e: Exception) {
            showFingerprintFailed()
        }
    }

    private fun onFingerprintAuthenticated(challenge: VaultKeyChallenge) {
        if (store.completeBiometricUnlock(challenge)) {
            unlockMethod = UnlockMethod.BIOMETRIC
            promptShown = true
            unlockSheet?.dismiss()
            unlockSheet = null
            render()
            com.scanwhirl.app.ui.kit.SwMotion.relockRing(lockButton)
            if (store.isConfirmationPending()) startRecoveryEnrollment(recoveryFlow.migrateLegacy)
        } else {
            showFingerprintFailed()
        }
    }

    /** Never a dead end: the error says so, and the passcode sheet comes back. */
    private fun showFingerprintFailed() {
        unlockSheet?.dismiss()
        unlockSheet = null
        showError(getString(R.string.vault_fingerprint_failed)) { showUnlock() }
    }

    /**
     * Creates the fingerprint wrap for a Vault that has none (fresh setup, restore, or an
     * upgrade from a build whose Keystore key is gone). A per-use auth-bound Keystore key can
     * only encrypt with a prompt-authorized cipher, so this is the one moment that can turn
     * fingerprint unlock back on: right after the user proved the passcode. Never blocks the
     * Vault and is asked at most once per screen.
     * DEVICE-UNPROVEN on hardware; tests drive [fingerprintStarter].
     */
    private fun offerFingerprintSetup() {
        if (fingerprintSetupAsked || !biometricHardwareReady() || store.canUseBiometric()) return
        fingerprintSetupAsked = true
        val challenge = try {
            store.beginKeystoreWrap()
        } catch (e: Exception) {
            return
        }
        val starter = fingerprintStarter
        if (starter != null) {
            if (starter(challenge)) {
                store.completeKeystoreWrap(challenge)
                render()
            }
            return
        }
        val cipher = challenge.cipher ?: return
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    // "Not now" or a cancel: the Vault stays open, the passcode keeps working.
                }

                override fun onAuthenticationFailed() = Unit

                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (store.completeKeystoreWrap(challenge)) render()
                }
            }
        )
        try {
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle(getString(R.string.vault_fingerprint_setup_title))
                    .setSubtitle(getString(R.string.vault_fingerprint_setup_note))
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    .setNegativeButtonText(getString(R.string.vault_not_now))
                    .setConfirmationRequired(false)
                    .build(),
                BiometricPrompt.CryptoObject(cipher)
            )
        } catch (e: Exception) {
            // No wrap this time; the passcode and recovery code still open the Vault.
        }
    }

    // ------------------------------------------------------------------
    // Files
    // ------------------------------------------------------------------

    private fun showAddFiles() {
        if (!store.isUnlocked()) {
            showUnlock()
            return
        }
        if (store.isConfirmationPending()) {
            showPendingNotice()
            return
        }
        val docs = runCatching { repo.listDocuments() }.getOrDefault(emptyList())
        if (docs.isEmpty()) {
            SwSheet.note(this, getString(R.string.vault_add_sheet_title), getString(R.string.vault_add_empty))
                .secure().show()
            return
        }
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.vault_add_sheet_title)
            .setMessage(R.string.vault_add_sheet_note)
            .setSecondary(R.string.vault_cancel)
            .build()
        // It lists library document names: private content on this dialog's own window.
        sheet.secure()
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        docs.take(20).forEach { doc ->
            body.addView(pickRow(doc.name, "${doc.pageCount}") {
                sheet.dismiss()
                addToVault(doc)
            })
        }
        sheet.setContent(body)
        sheet.show()
        sheet.view.applySystemBarsPadding(top = false)
    }

    private fun pickRow(title: String, meta: String, onClick: () -> Unit): View =
        LinearLayout(this).apply {
            id = R.id.vaultAddRow
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = SwStyle.dp(this@VaultActivity, 52f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            val d = resources.displayMetrics.density
            setPadding((2 * d).toInt(), (6 * d).toInt(), (2 * d).toInt(), (6 * d).toInt())
            addView(
                SwStyle.text(this@VaultActivity, 15f, SwStyle.color(this@VaultActivity, R.color.text_hologram_hi), bold = true).apply {
                    text = title
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(
                SwStyle.text(this@VaultActivity, 12f, SwStyle.color(this@VaultActivity, R.color.text_hologram_dim)).apply {
                    text = meta
                }
            )
        }

    private fun addToVault(doc: ScanDocument) {
        lifecycleScope.launch {
            try {
                val added = withContext(ioWork) { store.addDocumentWithResult(doc.id) }
                render()
                // SECURITY_JUDGE 1.3.0: never say "added" alone when the plaintext
                // original is still awaiting a checked purge; promise only the retry.
                val message = if (added.purgeComplete) R.string.vault_added
                else R.string.vault_added_purge_pending
                Toast.makeText(this@VaultActivity, message, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                showError(getString(R.string.vault_add_failed, e.message ?: ""))
            }
        }
    }

    private fun openEntry(entry: VaultStore.Entry) {
        if (entry.digital) {
            openDigitalEntry(entry)
            return
        }
        lifecycleScope.launch {
            try {
                val opened = withContext(ioWork) { store.openDocument(entry.id) }
                // H4: the Vault route is marked private for the viewer (FLAG_SECURE, always).
                startActivity(
                    PdfViewerActivity.privateFileIntent(
                        this@VaultActivity, opened.pdfFile.absolutePath, opened.name
                    )
                )
            } catch (e: Exception) {
                if (store.isConfirmationPending()) showPendingNotice()
                else showError(getString(R.string.vault_open_failed, e.message ?: ""))
            }
        }
    }

    /**
     * W7b-7: a digital entry opens read-only. An unlocked canonical goes straight to the private
     * viewer. A still-password-protected one asks for its password through the same protection
     * flow, verifies the lock record and hands the viewer a scoped plaintext copy.
     */
    private fun openDigitalEntry(entry: VaultStore.Entry) {
        lifecycleScope.launch {
            val opened = try {
                withContext(ioWork) { store.openDocument(entry.id) }
            } catch (e: Exception) {
                if (store.isConfirmationPending()) showPendingNotice()
                else showError(getString(R.string.vault_open_failed, e.message ?: ""))
                return@launch
            }
            if (!entry.locked) {
                startActivity(
                    PdfViewerActivity.privateFileIntent(
                        this@VaultActivity, opened.pdfFile.absolutePath, opened.name
                    )
                )
                return@launch
            }
            com.scanwhirl.app.tools.LockFlow.promptCurrentPassword(this@VaultActivity, entry.name) { password ->
                lifecycleScope.launch {
                    try {
                        val preview = withContext(ioWork) {
                            com.scanwhirl.app.util.DigitalProtection.previewVaultCopy(
                                this@VaultActivity, opened.pdfFile,
                                File(opened.dir, com.scanwhirl.app.store.DigitalStorage.LOCK), password
                            )
                        }
                        opened.dir.deleteRecursively()
                        startActivity(
                            PdfViewerActivity.privateFileIntent(
                                this@VaultActivity, preview.absolutePath, opened.name
                            )
                        )
                    } catch (e: com.scanwhirl.app.util.PdfProtection.WrongPassword) {
                        opened.dir.deleteRecursively()
                        Toast.makeText(this@VaultActivity, R.string.unlock_pdf_wrong, Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        opened.dir.deleteRecursively()
                        showError(getString(R.string.vault_open_failed, e.message ?: ""))
                    }
                }
            }
        }
    }

    private fun showEntryActions(entry: VaultStore.Entry) {
        val sheet = SwSheet.builder(this)
            .setTitle(entry.name)
            .setPrimary(R.string.vault_open) { openEntry(entry) }
            .setSecondary(R.string.vault_cancel)
            .build()
        val remove = SwStyle.text(this, 13.5f, SwStyle.color(this, R.color.laser_danger), bold = true).apply {
            text = getString(R.string.vault_remove)
            gravity = Gravity.CENTER
            minimumHeight = SwStyle.dp(this@VaultActivity, 44f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                sheet.dismiss()
                showRemovalChoices(entry)
            }
        }
        sheet.setContent(remove)
        // It shows a private Vault file name: secure this dialog's own window.
        sheet.secure()
        sheet.show()
        sheet.view.applySystemBarsPadding(top = false)
    }

    /**
     * V2R R1 (phone finding a): removing a Vault entry used to be a one-tap permanent delete.
     * The library copy was already removed when the file was added, so that lost the document.
     * Move-back is now the primary safe action; permanent deletion is separate and names the file.
     */
    private fun showRemovalChoices(entry: VaultStore.Entry) {
        val sheet = SwSheet.builder(this)
            .setTitle(entry.name)
            .setMessage(R.string.v2r_vault_remove_choices_note)
            .setPrimary(R.string.v2r_vault_move_back) { moveBackToLibrary(entry) }
            .setSecondary(R.string.sheet_cancel) { }
            .build()
        val delete = SwStyle.text(this, 14f, SwStyle.color(this, R.color.laser_danger), bold = true).apply {
            id = R.id.v2rVaultDeleteRow
            text = getString(R.string.v2r_vault_delete_forever)
            contentDescription = text
            gravity = Gravity.CENTER
            minimumHeight = SwStyle.dp(this@VaultActivity, 48f)
            isClickable = true
            SwStyle.asButton(this)
            setOnClickListener {
                sheet.dismiss()
                confirmDelete(entry)
            }
        }
        sheet.setContent(delete)
        sheet.secure().show()
        sheet.view.applySystemBarsPadding(top = false)
    }

    private fun confirmDelete(entry: VaultStore.Entry) {
        SwSheet.builder(this)
            .setTitle(getString(R.string.v2r_vault_delete_confirm_title, entry.name))
            .setMessage(getString(R.string.v2r_vault_delete_confirm_body, entry.name))
            .setPrimary(R.string.v2r_vault_delete_forever) {
                // A partial deletion must report, not crash the activity. The entry folder and
                // the durable add/move marker remain the retry authority.
                try {
                    store.removeFromVault(entry.id)
                    render()
                    Toast.makeText(this, R.string.vault_removed, Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    render()
                    Toast.makeText(this, R.string.vault_remove_failed, Toast.LENGTH_LONG).show()
                }
            }
            .setSecondary(R.string.sheet_cancel) { }
            .build()
            .secure()
            .show()
    }

    /**
     * Decrypt through the existing store API, publish an ordinary library document, verify it,
     * and only then remove the Vault entry. A failure never removes the encrypted source.
     * No password or recovery code is stored or logged on this path.
     */
    private fun decodablePage(file: File): Boolean {
        if (!file.isFile || file.length() == 0L) return false
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        return options.outWidth > 0 && options.outHeight > 0
    }

    private fun moveBackToLibrary(entry: VaultStore.Entry) {
        if (entry.digital) {
            // W7b-7: an explicit authenticated move-out: the decrypted entry is published as a
            // NEW digital library document by the verified restore transaction, and only then
            // is the encrypted Vault entry removed. The original Vault copy survives a failure.
            lifecycleScope.launch {
                try {
                    val moved = withContext(ioWork) { store.moveDigitalToLibrary(entry.id) }
                    render()
                    SwSheet.builder(this@VaultActivity)
                        .setTitle(R.string.v2r_vault_move_back)
                        .setMessage(getString(R.string.v2r_vault_move_back_done, moved.name))
                        .setPrimary(android.R.string.ok) { }
                        .build()
                        .secure()
                        .show()
                } catch (e: Exception) {
                    showError(getString(R.string.v2r_vault_move_back_failed, entry.name))
                }
            }
            return
        }
        lifecycleScope.launch {
            // Declared outside the try so every outcome can be reported exactly as it happened.
            var opened: VaultStore.Opened? = null
            var created: ScanDocument? = null
            var failed = false
            var removeFailed = false
            var pdfLocked = false
            try {
                withContext(ioWork) {
                    failCreateForTest?.let { throw it }
                    opened = store.openDocument(entry.id)
                    val expected = opened!!.pageFiles.size
                    // A2: rebuilding the PDF from decrypted page images would silently remove
                    // this PDF's own password. Refuse and keep the Vault entry intact.
                    val sourcePdf = opened!!.pdfFile
                    if (sourcePdf != null && com.scanwhirl.app.util.PdfProtection.isEncrypted(sourcePdf) != false) {
                        pdfLocked = true
                        throw VaultStorePdfPassword()
                    }
                    // Keep the store's PageOrder; never re-sort by file name. The save path reads
                    // one page at a time, so no list of page bytes is held in memory.
                    // These are this app's own decrypted cache files; the save path reads one
                    // page at a time through the resolver, so no page-byte list is held in memory.
                    val uris = opened!!.pageFiles.map { Uri.fromFile(it) }
                    // A5: a stable journal makes a retry after a kill replay the same target
                    // instead of creating a second Library document.
                    val reviewDir = store.rasterMoveReviewDir(entry.id)
                    if (!reviewDir.mkdirs() && !reviewDir.isDirectory) {
                        throw IOException("Could not prepare the move-out")
                    }
                    created = repo.saveScan(uris, null, suggestedName = entry.name, reviewDir = reviewDir)
                    val doc = created!!
                    val verified = !failVerifyForTest && doc.name.isNotBlank() &&
                        doc.pageCount == expected && doc.pageFiles.size == expected &&
                        doc.pageFiles.all { decodablePage(it) }
                    if (!verified) throw IllegalStateException("Library copy did not verify")
                    // The published copy is verified; a durable receipt lets startup finish the
                    // removal even if the process dies before the line below.
                    store.recordRasterMove(entry.id, doc.id, expected)
                    com.scanwhirl.app.store.OpFaults.at("vault:raster_move:published")
                    try {
                        failRemoveForTest?.let { throw it }
                        store.removeFromVault(entry.id)
                        store.clearRasterMove(entry.id)
                        com.scanwhirl.app.store.OpFaults.at("vault:raster_move:done")
                    } catch (t: Throwable) {
                        // Keep BOTH copies and say so; never claim the Vault is unchanged here.
                        // The receipt and review journal stay for the startup/retry path.
                        removeFailed = true
                    }
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                // A simulated process kill runs no cleanup: the receipt/journal must survive.
                if (t is com.scanwhirl.app.store.SimulatedProcessDeath) throw t
                failed = true
            } finally {
                opened?.dir?.deleteRecursively()
            }

            var cleanupFailed = false
            if (failed && created != null) {
                withContext(ioWork) {
                    // A failed move-back copy is a user-visible document: Trash is the only
                    // allowed removal route, never a direct purge.
                    runCatching { repo.moveToTrash(created!!.id) }
                    cleanupFailed = repo.getDocument(created!!.id) != null
                    if (!cleanupFailed) store.clearRasterMove(entry.id)
                }
            } else if (failed) {
                withContext(ioWork) { store.clearRasterMove(entry.id) }
            }
            render()
            val body = when {
                pdfLocked -> getString(R.string.locked_source_refused, entry.name)
                failed && cleanupFailed -> getString(R.string.v2r_vault_move_back_cleanup_failed)
                failed && created != null -> getString(R.string.v2r_vault_move_back_verify_failed)
                failed -> getString(R.string.v2r_vault_move_back_failed, entry.name)
                removeFailed -> getString(R.string.v2r_vault_move_back_remove_failed)
                else -> getString(R.string.v2r_vault_move_back_done, created!!.name)
            }
            SwSheet.builder(this@VaultActivity)
                .setTitle(R.string.v2r_vault_move_back)
                .setMessage(body)
                .setPrimary(android.R.string.ok) { }
                .build()
                .secure()
                .show()
        }
    }

    private class VaultStorePdfPassword : IOException("The PDF has its own password")

    // ------------------------------------------------------------------
    // Backup, restore
    // ------------------------------------------------------------------

    private fun startBackup() {
        if (!store.isSetUp()) {
            SwSheet.note(this, getString(R.string.vault_backup_button), getString(R.string.vault_backup_requires_setup))
                .secure().show()
            return
        }
        val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        createBackup.launch(getString(R.string.vault_backup_name, stamp))
    }

    private fun startRestore() {
        openBackup.launch(arrayOf("*/*"))
    }

    private fun writeBackup(uri: Uri) {
        lifecycleScope.launch {
            val temp = File(cacheDir, "vault-backup-${System.currentTimeMillis()}.swvault")
            try {
                // S4/A3: the destination must be new or empty. SafeDestination never truncates
                // or deletes: it appends, then reads the stored bytes back and requires the
                // exact archive hash.
                if (!SafeDestination.isProvablyEmpty(contentResolver, uri)) {
                    Toast.makeText(this@VaultActivity, R.string.backup_new_file_required, Toast.LENGTH_LONG).show()
                    return@launch
                }
                withContext(ioWork) {
                    store.exportBackup(temp)
                    SafeDestination.publish(contentResolver, uri, temp)
                }
                Toast.makeText(this@VaultActivity, R.string.vault_backup_done, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                showError(getString(R.string.vault_backup_failed, e.message ?: ""))
            } finally {
                temp.delete()
            }
        }
    }

    private fun readBackup(uri: Uri) {
        lifecycleScope.launch {
            val temp = File(cacheDir, "vault-restore-${System.currentTimeMillis()}.swvault")
            try {
                val result = com.scanwhirl.app.util.BoundedCopy.copy(
                    this@VaultActivity, uri, temp, com.scanwhirl.app.store.backup.FullBackup.MAX_ARCHIVE_BYTES
                )
                if (result == com.scanwhirl.app.util.BoundedCopy.Result.CANCELLED) return@launch
                if (result != com.scanwhirl.app.util.BoundedCopy.Result.OK) {
                    showError(getString(when (result) {
                        com.scanwhirl.app.util.BoundedCopy.Result.TOO_LARGE -> R.string.s6c_backup_too_large
                        com.scanwhirl.app.util.BoundedCopy.Result.NO_SPACE -> R.string.s6c_backup_no_space
                        else -> R.string.s6c_backup_unreadable
                    }))
                    return@launch
                }
                pickedRestore?.let { com.scanwhirl.app.util.BoundedCopy.release(it) }
                pickedRestore = temp
                showRestoreCode(temp)
            } catch (e: Exception) {
                com.scanwhirl.app.util.BoundedCopy.release(temp)
                if (e is kotlinx.coroutines.CancellationException) throw e
                showError(getString(R.string.vault_restore_failed, e.message ?: ""))
            } finally {
                if (pickedRestore != temp) com.scanwhirl.app.util.BoundedCopy.release(temp)
            }
        }
    }

    private fun showRestoreCode(file: File) {
        var restoreJob: kotlinx.coroutines.Job? = null
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val field = codeField(R.string.vault_recovery_hint, R.id.vaultRestoreCode, maxLength = 40)
        content.addView(field)
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.vault_restore_title)
            .setMessage(R.string.vault_restore_note)
            .setContent(content)
            .setSecondary(R.string.vault_cancel) { com.scanwhirl.app.util.BoundedCopy.release(file) }
            .build()
        // It accepts the recovery code of the backup: secure this dialog's own window.
        sheet.secure()
        sheet.setOnDismissListener {
            restoreJob?.cancel()
            com.scanwhirl.app.util.BoundedCopy.release(file)
        }
        sheet.setPrimary(R.string.vault_restore_primary)
        sheet.keepOpenOnPrimary()
        sheet.primaryButton.setOnClickListener {
            val code = field.text()
            if (VaultCrypto.isRecoveryCode(code).not()) {
                field.setError(getString(R.string.vault_recovery_wrong))
                return@setOnClickListener
            }
            sheet.primaryButton.isEnabled = false
            restoreJob = lifecycleScope.launch {
                try {
                    kotlinx.coroutines.runInterruptible(ioWork) { store.importBackup(file, code) }
                    // A restore replaces the Vault identity: a prepared code or a confirmation
                    // from before it must not survive (review MUST-FIX 1).
                    dropRetainedSecrets()
                    // R02 F1: the restore dropped the old fingerprint wrap, so the new-passcode
                    // step must be able to offer building one for the restored key.
                    fingerprintSetupAsked = false
                    restoreJob = null
                    sheet.dismiss()
                    com.scanwhirl.app.util.BoundedCopy.release(file)
                    unlockMethod = UnlockMethod.RECOVERY
                    render()
                    Toast.makeText(this@VaultActivity, R.string.vault_restore_done, Toast.LENGTH_LONG).show()
                    showNewPasscode(afterRestore = true)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) {
                        com.scanwhirl.app.util.BoundedCopy.release(file)
                        throw e
                    }
                    restoreJob = null
                    com.scanwhirl.app.util.BoundedCopy.release(file)
                    sheet.dismiss()
                    if (e is com.scanwhirl.app.store.backup.BackupResourceException) {
                        showError(getString(if (e.noSpace) R.string.s6c_backup_no_space else R.string.s6c_backup_limits))
                    } else {
                        showError(getString(R.string.vault_restore_failed, e.message ?: ""))
                    }
                    sheet.primaryButton.isEnabled = true
                }
            }
        }
        sheet.show()
        sheet.view.applySystemBarsPadding(top = false)
        field.editText.requestFocus()
    }

    // ------------------------------------------------------------------
    // Options, passcode, recovery
    // ------------------------------------------------------------------

    private fun showMore() {
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.vault_more_title)
            .setSecondary(R.string.vault_cancel)
            .build()
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pending = store.isUnlocked() && store.isConfirmationPending()
        if (!store.isUnlocked()) {
            body.addView(optionRow(getString(R.string.vault_unlock_first)) {
                sheet.dismiss()
                showUnlock()
            })
        } else {
            // H1: change-passcode, backup and restore wait for the four-character check.
            if (!pending) body.addView(optionRow(getString(R.string.vault_change_passcode)) {
                sheet.dismiss()
                showNewPasscode(afterRestore = false)
            })
            body.addView(optionRow(getString(R.string.vault_lock_now)) {
                sheet.dismiss()
                store.lock()
                // H3: a lock drops any retained code and its sheet at once.
                dropRetainedSecrets()
                unlockMethod = UnlockMethod.PASSCODE
                promptShown = false
                render()
                maybePromptOnOpen()
            })
        }
        if (store.hasLegacyPin() && !pending) {
            body.addView(optionRow(getString(R.string.vault_migrate_legacy)) {
                sheet.dismiss()
                if (store.isUnlocked()) showLegacyPin(migrateOnly = true) else showUnlock()
            })
        }
        // Recovery-code (re)enrollment stays available: it is how a pending setup finishes.
        body.addView(optionRow(getString(R.string.vault_recovery_button)) {
            sheet.dismiss()
            showRecoveryInfo()
        })
        if (!pending) {
            body.addView(optionRow(getString(R.string.vault_restore_title)) {
                sheet.dismiss()
                startRestore()
            })
            body.addView(optionRow(getString(R.string.vault_backup_button)) {
                sheet.dismiss()
                startBackup()
            })
        }
        sheet.setContent(body)
        // Vault sheets always get their own FLAG_SECURE: their window sits above the secured
        // activity and lists private names and actions.
        sheet.secure()
        sheet.show()
        sheet.view.applySystemBarsPadding(top = false)
    }

    private fun optionRow(label: String, onClick: () -> Unit): View =
        SwStyle.text(this, 15f, SwStyle.color(this, R.color.text_hologram_hi), bold = true).apply {
            text = label
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = SwStyle.dp(this@VaultActivity, 48f)
            isClickable = true
            isFocusable = true
            setPadding(SwStyle.dp(this@VaultActivity, 2f), 0, SwStyle.dp(this@VaultActivity, 2f), 0)
            setOnClickListener { onClick() }
        }

    private fun showRecoveryInfo() {
        if (!store.isSetUp()) {
            SwSheet.note(this, getString(R.string.vault_recovery_button), getString(R.string.vault_backup_requires_setup))
                .secure().show()
            return
        }
        SwSheet.builder(this)
            .setTitle(R.string.vault_recovery_button)
            .setMessage(R.string.vault_recovery_explain)
            .setPrimary(R.string.vault_recovery_make_new) {
                // H2: seal now, write only after the four-character check. Also the way a
                // pending setup finishes (re-enrollment).
                if (!store.isUnlocked()) showUnlock() else startRecoveryEnrollment(migrateLegacy = false)
            }
            .setSecondary(R.string.vault_cancel)
            .build()
            .secure()
            .show()
    }

    private fun showNewPasscode(afterRestore: Boolean) {
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pass = passcodeField(R.string.vault_passcode_hint, R.id.vaultNewPasscode)
        val confirm = passcodeField(R.string.vault_passcode_confirm_hint, R.id.vaultNewPasscodeConfirm)
        content.addView(pass)
        content.addView(
            confirm,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = SwStyle.dp(this@VaultActivity, 10f) }
        )
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.vault_new_passcode_title)
            .setMessage(R.string.vault_new_passcode_note)
            .setContent(content)
            .setSecondary(R.string.vault_cancel)
            .build()
        // It accepts the new passcode: secure this dialog's own window.
        sheet.secure()
        sheet.setPrimary(R.string.vault_save)
        sheet.keepOpenOnPrimary()
        sheet.primaryButton.setOnClickListener {
            val code = pass.text()
            val again = confirm.text()
            pass.setError(null)
            confirm.setError(null)
            when {
                code.length < VaultStore.MIN_PASSCODE_LENGTH || !code.all { it.isDigit() } ->
                    pass.setError(getString(R.string.vault_passcode_short))
                code != again -> confirm.setError(getString(R.string.vault_passcode_mismatch))
                else -> keyWorkOffMain(sheet.primaryButton) {
                    try {
                        withContext(cpuWork) { store.changePasscode(code) }
                    } catch (e: VaultLockedException) {
                        pass.setError(getString(R.string.vault_unlock_first))
                        return@keyWorkOffMain
                    } catch (e: VaultPendingException) {
                        // R02 F2: a setup check still owed must never crash this coroutine
                        // (keyWorkOffMain has no handler); say why and offer the way out.
                        sheet.dismiss()
                        render()
                        showPendingNotice()
                        return@keyWorkOffMain
                    }
                    sheet.dismiss()
                    render()
                    offerFingerprintSetup()
                    Toast.makeText(this@VaultActivity, R.string.vault_passcode_changed, Toast.LENGTH_SHORT).show()
                    if (afterRestore) Toast.makeText(
                        this@VaultActivity, R.string.vault_restore_done, Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        sheet.show()
        sheet.view.applySystemBarsPadding(top = false)
        pass.editText.requestFocus()
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------

    private fun passcodeField(hintRes: Int, id: Int, maxLength: Int = 32): PasswordField =
        PasswordField(this).apply {
            showStrength = false
            editText.id = id
            editText.hint = getString(hintRes)
            editText.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            editText.filters = arrayOf(InputFilter.LengthFilter(maxLength))
        }

    private fun codeField(hintRes: Int, id: Int, maxLength: Int): PasswordField =
        PasswordField(this).apply {
            showStrength = false
            editText.id = id
            editText.hint = getString(hintRes)
            editText.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            editText.transformationMethod = null
            editText.filters = arrayOf(InputFilter.LengthFilter(maxLength))
            editText.letterSpacing = 0.08f
        }

    /**
     * S1: the recovery code never goes to the clipboard (see [saveRecoveryCode]); the user
     * picks a file and only the code plus one warning line is written there.
     */
    private fun hasRecoverySaveProof(code: String): Boolean {
        val proof = recoveryFlow.savedProof ?: return false
        return store.isUnlocked() && proof.code == code &&
            proof.epoch == recoveryFlow.saveEpoch && proof.session == VaultSession.sessionIdentity() &&
            proof.vaultIdentity != null && proof.vaultIdentity == store.vaultIdentity()
    }

    private fun startSaveRecoveryCode(code: String) {
        if (recoveryFlow.code != code || !store.isUnlocked() ||
            recoveryFlow.pickerOutstanding || recoveryFlow.writingEpoch != null) return
        val session = VaultSession.sessionIdentity() ?: return
        recoveryFlow.pendingSave = PendingSave(code, recoveryFlow.vaultIdentity, recoveryFlow.saveEpoch, session)
        recoveryFlow.pickerOutstanding = true
        try {
            saveRecoveryCode.launch(getString(R.string.vault_recovery_file_name))
        } catch (e: Exception) {
            recoveryFlow.pendingSave = null
            recoveryFlow.pickerOutstanding = false
            Toast.makeText(this, R.string.vault_recovery_file_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun handleRecoverySaveResult(uri: Uri?) {
        val save = recoveryFlow.pendingSave
        recoveryFlow.pendingSave = null
        recoveryFlow.pickerOutstanding = false
        // Cancel: the user picked nothing, so there is nothing to write and nothing to report.
        if (uri == null) return
        if (save == null) {
            // The process was killed while the picker was open, so the one-time code is gone (it
            // is never persisted). A locked Vault gets nothing at all (review VAULT-F1: no secret
            // and no dead end on the lock screen); an open one says what happened. A3: the
            // picker may have returned an existing document; never delete it.
            if (store.isUnlocked()) showError(getString(R.string.vault_recovery_code_lost))
            return
        }
        if (!saveStillValid(save)) {
            // A late result: the Vault relocked (session expiry, "Lock now"), a new flow replaced
            // this one, or a restore swapped the Vault under it. The code must not be written to
            // the file picked before that, and nothing is raised over the screen: the code on
            // screen belongs to a flow that no longer holds, so it is dropped too (H3).
            dropRetainedSecrets()
            return
        }
        recoveryFlow.writingEpoch = save.epoch
        writeRecoveryCode(uri, save)
    }

    /** The same code still on screen, unlocked, same Vault: only then may the code be written. */
    private fun saveStillValid(save: PendingSave): Boolean {
        if (!store.isUnlocked() || save.session != VaultSession.sessionIdentity()) return false
        // A new enrollment (or the confirm step) replaced the code on screen: this result is stale.
        if (recoveryFlow.code != save.code || recoveryFlow.saveEpoch != save.epoch) return false
        val identity = store.vaultIdentity() ?: return false
        return identity == save.vaultIdentity
    }

    private fun writeRecoveryCode(uri: Uri, save: PendingSave) {
        val code = save.code
        lifecycleScope.launch {
            var temp: File? = null
            try {
                withContext(ioWork) {
                    // A3: write a private temp, then publish only into a provably empty
                    // destination. SafeDestination never truncates or deletes and requires the
                    // stored bytes to hash exactly like the temp.
                    if (!saveStillValid(save)) throw StaleRecoverySave()
                    if (!SafeDestination.isProvablyEmpty(contentResolver, uri)) {
                        throw IOException("The chosen file is not empty")
                    }
                    temp = File(cacheDir, "recovery-code-${System.nanoTime()}.txt")
                    temp!!.writeBytes(recoveryFileText(code).toByteArray(Charsets.UTF_8))
                    if (!saveStillValid(save)) throw StaleRecoverySave()
                    SafeDestination.publish(contentResolver, uri, temp!!)
                }
                if (!saveStillValid(save)) {
                    // The secret must not be marked saved if the flow is stale. The destination
                    // is left alone: it may have existed before the picker returned it.
                    return@launch
                }
                recoveryFlow.savedProof = save
                enrollmentSheet?.primaryButton?.apply {
                    isEnabled = true
                    alpha = 1f
                }
                Toast.makeText(this@VaultActivity, R.string.vault_recovery_file_done, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                // The exception CLASS only. Its message (and its cause/suppressed entries) can
                // carry a provider path or a document name, so neither the message nor the
                // throwable is logged; the fixed UI text below is all the user sees.
                Log.w(TAG, "saving the recovery code file failed: ${e.javaClass.name}")
                if (e !is StaleRecoverySave && saveStillValid(save)) {
                    showError(getString(R.string.vault_recovery_file_failed))
                }
            } finally {
                temp?.delete()
                if (recoveryFlow.writingEpoch == save.epoch) recoveryFlow.writingEpoch = null
            }
        }
    }

    private class StaleRecoverySave : IOException("The recovery-code flow is stale")

    /** The whole saved file: the code and one instruction line, nothing else. */
    internal fun recoveryFileText(code: String): String =
        VaultCrypto.formatRecoveryCode(code) + "\n" + getString(R.string.vault_recovery_copy_warning) + "\n"

    private fun showError(message: String, after: (() -> Unit)? = null) {
        SwSheet.builder(this)
            .setTitle(R.string.vault_screen_title)
            .setMessage(message)
            .setPrimary(R.string.sheet_got_it) { after?.invoke() }
            .build()
            .secure()
            .show()
    }
}
