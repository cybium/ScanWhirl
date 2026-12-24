package scanwhirl.prototype.routines;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Host-side experiment. Resolves only small, bounded phrases to proposals or help.
 * Has no document, Android, network, executable callback, history or storage dependency.
 */
public final class LocalRoutines {
    private static final int MAX_INPUT_CHARS = 160;
    private static final Pattern NON_INPUT_CODEPOINT = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}]");
    private static final Pattern SPACE = Pattern.compile("\\p{Zs}+");

    private static final Set<String> READ = Set.of(
        "read text", "extract text", "extract the text", "copy text from this pdf",
        "read the text in this pdf", "read text from a document", "read the text",
        "टेक्स्ट पढ़ें", "टेक्स्ट निकालें", "इस पीडीएफ का टेक्स्ट निकालें",
        "इस pdf से टेक्स्ट निकालें", "is pdf ka text nikalo"
    );
    private static final Set<String> SEARCHABLE = Set.of(
        "make a searchable pdf", "make this pdf searchable", "searchable pdf",
        "make the text searchable", "make a pdf i can search",
        "खोजने योग्य पीडीएफ बनाएँ", "खोजने योग्य pdf बनाएँ",
        "इस pdf को खोजने योग्य बनाएँ", "is pdf ko searchable banao"
    );
    private static final Set<String> MEANING = Set.of(
        "ocr", "ocr this", "ocr this pdf", "run ocr", "what does ocr do",
        "इस pdf का ocr करें", "ओसीआर", "ओसीआर करें", "ocr क्या करता है",
        "is pdf ka ocr karo"
    );
    private static final Set<String> SIGN_HELP = Set.of(
        "how do i sign a pdf", "how can i sign this", "how does sign work",
        "pdf पर हस्ताक्षर कैसे करें", "हस्ताक्षर कैसे करें"
    );

    public enum Decision {
        EMPTY, UNSUPPORTED, CLARIFY_OCR, OFFER_READ_TEXT, OFFER_SEARCHABLE_PDF, EXPLAIN_SIGN
    }

    public enum Script {
        ENGLISH("en"), HINDI("hi"), ENGLISH_HINDI("en+hi");
        private final String tag;
        Script(String tag) { this.tag = tag; }
    }

    public enum Completion { COMPLETE, PARTIAL, CANCELLED, UNAVAILABLE }

    public static Decision propose(String input) {
        if (input == null || input.isEmpty()) return Decision.EMPTY;
        if (input.length() > MAX_INPUT_CHARS || NON_INPUT_CODEPOINT.matcher(input).find()) {
            return Decision.UNSUPPORTED;
        }
        String s = Normalizer.normalize(input, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        if (s.length() > MAX_INPUT_CHARS || NON_INPUT_CODEPOINT.matcher(s).find()) {
            return Decision.UNSUPPORTED;
        }
        s = SPACE.matcher(s).replaceAll(" ").trim();
        if (s.isEmpty()) return Decision.EMPTY;
        if (".?!।".indexOf(s.charAt(s.length() - 1)) >= 0) {
            s = s.substring(0, s.length() - 1).trim();
        }
        if (READ.contains(s)) return Decision.OFFER_READ_TEXT;
        if (SEARCHABLE.contains(s)) return Decision.OFFER_SEARCHABLE_PDF;
        if (MEANING.contains(s)) return Decision.CLARIFY_OCR;
        if (SIGN_HELP.contains(s)) return Decision.EXPLAIN_SIGN;
        return Decision.UNSUPPORTED;
    }

    /**
     * Future integration must supply a review from the exact current OCR operation.
     * This type is only a policy input in the host trial, not proof that OCR rendered or ran.
     */
    public static Optional<ReadTextRecipe> rememberReadText(
            boolean choseSaveRoutine, Script actualScript, Completion completion,
            int completedPages, int totalPages, boolean extractedAnyText) {
        if (!choseSaveRoutine || actualScript == null || completion != Completion.COMPLETE
                || totalPages <= 0 || completedPages != totalPages || !extractedAnyText) {
            return Optional.empty();
        }
        return Optional.of(new ReadTextRecipe(actualScript));
    }

    /** No filenames, IDs, OCR results, prompts, ink, or commands in the storage schema. */
    public static final class ReadTextRecipe {
        private static final String PREFIX = "v1:read_text:";
        private final Script script;
        private ReadTextRecipe(Script script) { this.script = script; }
        public Script script() { return script; }
        public String settingsOnlyValue() { return PREFIX + script.tag; }

        public static Optional<ReadTextRecipe> parse(String input) {
            for (Script script : Script.values()) {
                if ((PREFIX + script.tag).equals(input)) return Optional.of(new ReadTextRecipe(script));
            }
            return Optional.empty();
        }
    }

    private LocalRoutines() {}
}
