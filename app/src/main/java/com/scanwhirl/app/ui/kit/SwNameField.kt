package com.scanwhirl.app.ui.kit

import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.scanwhirl.app.R
import com.scanwhirl.app.util.OutputNames

/**
 * 1.4.0 R1 — THE file-name field (rename, save-as, every tool output).
 *
 * A visible "File name" label, a minimum 52dp field with a fixed read-only extension
 * suffix, and one inline hint/warning line under it. The field reports a collision against the
 * Library with the exact fallback name the save will use, and an invalid-character message for
 * `\ / : * ? " < > |`. It never blocks typing; the host decides when to save.
 *
 * Usage:
 * ```
 * val name = SwNameField.create(
 *     this,
 *     initial = "Rent agreement - compressed",
 *     suffix = ".pdf",
 *     existingNames = { repository.allNames() },
 *     exceptName = null,
 *     onChange = { applyRunEnabled() }
 * )
 * root.addView(name)
 * val safe = name.finalName()      // "Rent agreement - compressed (2)" when needed
 * val warning = name.error()       // the visible inline message, or null
 * ```
 */
class SwNameField(context: Context) : LinearLayout(context) {

    val labelView: TextView
    val input: EditText
    val suffixView: TextView
    val hintView: TextView

    private val field: LinearLayout
    private var existingNames: () -> Set<String> = { emptySet() }
    private var exceptName: String? = null
    private var changeListener: ((String) -> Unit)? = null
    private var message: String? = null
    private var bound = false

    init {
        id = R.id.swNameField
        orientation = VERTICAL

        labelView = SwStyle.text(
            context, SwType.LABEL_SP, SwStyle.color(context, R.color.tok_text_2), bold = true
        ).apply {
            id = R.id.swNameLabel
            text = context.getString(R.string.kit_file_name)
        }
        addView(
            labelView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = SwStyle.dp(context, 6f)
            }
        )

        field = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = SwStyle.dp(context, 52f)
            setPadding(
                SwStyle.dp(context, 14f), 0, SwStyle.dp(context, 14f), 0
            )
            background = fieldFace(focused = false)
        }

        input = EditText(context).apply {
            id = R.id.swNameInput
            background = null
            setPadding(0, 0, 0, 0)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, SwType.BODY_SP)
            typeface = SwType.of(context, SwType.SEMIBOLD)
            setTextColor(SwStyle.color(context, R.color.tok_text))
            setHintTextColor(SwStyle.color(context, R.color.tok_text_3))
            hint = context.getString(R.string.kit_file_name)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE
            maxLines = 1
            isSingleLine = true
            includeFontPadding = com.scanwhirl.app.util.AppLanguage.showingHindi(context)
        }
        input.setOnFocusChangeListener { _, focused -> field.background = fieldFace(focused) }
        field.addView(
            input,
            LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        )

        suffixView = SwStyle.text(
            context, SwType.LABEL_SP, SwStyle.color(context, R.color.tok_text_2), bold = true
        ).apply {
            id = R.id.swNameSuffix
            maxLines = 1
            includeFontPadding = com.scanwhirl.app.util.AppLanguage.showingHindi(context)
            visibility = GONE
        }
        field.addView(
            suffixView,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = SwStyle.dp(context, 4f)
            }
        )

        addView(
            field,
            LayoutParams(LayoutParams.MATCH_PARENT, SwStyle.dp(context, 52f))
        )

        hintView = SwStyle.text(
            context, SwType.CAPTION_SP, SwStyle.color(context, R.color.tok_text_3)
        ).apply {
            id = R.id.swNameHint
            visibility = GONE
            maxLines = 3
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        }
        addView(
            hintView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = SwStyle.dp(context, 6f)
            }
        )
    }

    /** Keep suggestions legible beside the extension in sheets and full-screen tools.
     * Input remains one logical filename and the keyboard still offers Done.
     */
    private fun wrapSuggestion() {
        input.apply {
            setHorizontallyScrolling(false)
            maxLines = 3
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            val inset = SwStyle.dp(context, 8f)
            setPadding(0, inset, 0, inset)
            minimumHeight = SwStyle.dp(context, 52f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        field.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    /** The trimmed text the user typed (no extension, no sanitising). */
    fun getName(): String = input.text?.toString()?.trim().orEmpty()

    /**
     * The collision-free name the save would publish: the typed name sanitised by
     * [OutputNames] and given " (2)", " (3)", ... when the Library already holds it
     * (the document named by `exceptName` is not treated as a collision).
     */
    fun finalName(): String {
        val typed = getName()
        val others = existingNames().filterNot { existing ->
            exceptName != null && existing.trim().equals(exceptName, ignoreCase = true)
        }
        return OutputNames.uniqueName(typed, others)
    }

    /** The visible inline message (invalid characters or the collision note), or null. */
    fun error(): String? = message

    /** Shows the message the host may already know (e.g. a save failure); null clears it. */
    fun showMessage(text: CharSequence?, warning: Boolean = true): SwNameField = apply {
        hintView.text = text
        hintView.visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
        hintView.setTextColor(
            SwStyle.color(context, if (warning) R.color.tok_warn else R.color.tok_danger)
        )
        message = text?.toString()
    }

    private fun bind(
        initial: CharSequence,
        suffix: CharSequence?,
        existingNames: () -> Set<String>,
        exceptName: String?,
        onChange: ((String) -> Unit)?
    ) {
        this.existingNames = existingNames
        this.exceptName = exceptName
        changeListener = onChange
        suffixView.text = suffix
        suffixView.visibility = if (suffix.isNullOrBlank()) View.GONE else View.VISIBLE
        bound = true
        input.setText(initial)
        input.setSelection(input.text?.length ?: 0)
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (bound) evaluate()
            }
        })
        evaluate()
    }

    private fun evaluate() {
        val typed = getName()
        val invalid = typed.isNotEmpty() && INVALID_CHARS.containsMatchIn(typed)
        val collision = !invalid && typed.isNotEmpty() && collides(typed)
        message = when {
            invalid -> context.getString(R.string.kit_name_invalid)
            collision -> context.getString(R.string.kit_name_collision, typed, finalName())
            else -> null
        }
        hintView.text = message
        hintView.visibility = if (message == null) View.GONE else View.VISIBLE
        hintView.setTextColor(
            SwStyle.color(context, if (invalid) R.color.tok_danger else R.color.tok_warn)
        )
        changeListener?.invoke(typed)
    }

    private fun collides(typed: String): Boolean =
        existingNames().any { existing ->
            val other = existing.trim()
            other.isNotEmpty() &&
                !other.equals(exceptName?.trim(), ignoreCase = true) &&
                other.equals(typed, ignoreCase = true)
        }

    private fun fieldFace(focused: Boolean): android.graphics.drawable.GradientDrawable =
        SwStyle.rounded(
            context,
            SwStyle.color(context, R.color.tok_surface),
            radiusDp = SwStyle.RADIUS_CONTROL_DP,
            stroke = SwStyle.color(
                context,
                if (focused) R.color.tok_accent else R.color.tok_hairline_functional
            ),
            strokeDp = if (focused) 2f else 1f
        )

    companion object {
        /** The illegal file-name characters from the spec (the visible message lists them). */
        private val INVALID_CHARS = Regex("[\\\\/:*?\"<>|]")

        /**
         * Builds the field. [existingNames] is read lazily on every edit/final query, so a
         * caller never has to refresh the field after the Library changes. [exceptName] is the
         * name this rename is allowed to keep (the document's own current name).
         */
        fun create(
            context: Context,
            initial: CharSequence,
            suffix: CharSequence?,
            existingNames: () -> Set<String>,
            exceptName: String? = null,
            onChange: ((String) -> Unit)? = null
        ): SwNameField = SwNameField(context).apply {
            bind(initial, suffix, existingNames, exceptName, onChange)
            wrapSuggestion()
        }
    }
}
