package scanwhirl.prototype.routines;

import java.util.Optional;
import static scanwhirl.prototype.routines.LocalRoutines.Completion.*;
import static scanwhirl.prototype.routines.LocalRoutines.Decision.*;
import static scanwhirl.prototype.routines.LocalRoutines.Script.*;

/** Standalone, network-free fixture. No test framework, Android SDK, user data, or emulator. */
public final class LocalRoutinesProof {
    private static int checked;
    private static void assertEqual(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("case " + (checked + 1) + ": expected " + expected + ", got " + actual);
        }
        checked++;
    }

    private static void routes(LocalRoutines.Decision expected, String... phrases) {
        for (String phrase : phrases) assertEqual(expected, LocalRoutines.propose(phrase));
    }

    public static void main(String... args) {
        routes(EMPTY, "", "   ", (String) null);
        routes(OFFER_READ_TEXT, "Extract text", "read the text in this PDF", "Read  text.",
            "इस PDF से टेक्स्ट निकालें", "इस पीडीएफ का टेक्स्ट निकालें।",
            "is PDF ka text nikalo", "ＲＥＡＤ　ＴＥＸＴ");
        routes(OFFER_SEARCHABLE_PDF, "Make this PDF searchable", "searchable PDF",
            "खोजने योग्य PDF बनाएँ।", "is PDF ko searchable banao");
        routes(CLARIFY_OCR, "OCR", "OCR this PDF", "इस PDF का OCR करें", "ओसीआर करें",
            "is PDF ka OCR karo");
        routes(EXPLAIN_SIGN, "How do I sign a PDF?", "PDF पर हस्ताक्षर कैसे करें?");
        routes(UNSUPPORTED, "don't read text", "do not OCR this", "do not sign",
            "read text and share it", "read then delete", "sign all 3 files",
            "stamp my signature", "OCR all PDFs", "OCR these PDFs", "read text from 'Grades.pdf'",
            "extract text; sign", "searchable PDF then publish", "read text. make a searchable pdf",
            "don't make this pdf searchable", "इस pdf का टेक्स्ट मत निकालें",
            "PDF पर हस्ताक्षर करें", "text ko email karo", "merge A and B",
            "extract text\nshare", "read\ttext", "rea\u200bd text", "read text\u202e",
            "read text!!", "not: ocr", "x".repeat(161), "उ".repeat(161));
        assertEqual("v1:read_text:hi",
            LocalRoutines.rememberReadText(true, HINDI, COMPLETE, 3, 3, true)
                .orElseThrow().settingsOnlyValue());
        assertEqual("v1:read_text:en+hi",
            LocalRoutines.rememberReadText(true, ENGLISH_HINDI, COMPLETE, 2, 2, true)
                .orElseThrow().settingsOnlyValue());
        assertEqual(Optional.empty(), LocalRoutines.rememberReadText(false, HINDI, COMPLETE, 1, 1, true));
        assertEqual(Optional.empty(), LocalRoutines.rememberReadText(true, HINDI, PARTIAL, 1, 2, true));
        assertEqual(Optional.empty(), LocalRoutines.rememberReadText(true, HINDI, COMPLETE, 1, 2, true));
        assertEqual(Optional.empty(), LocalRoutines.rememberReadText(true, HINDI, COMPLETE, 2, 1, true));
        assertEqual(Optional.empty(), LocalRoutines.rememberReadText(true, HINDI, UNAVAILABLE, 0, 2, false));
        assertEqual(Optional.empty(), LocalRoutines.rememberReadText(true, HINDI, CANCELLED, 1, 2, true));
        assertEqual(Optional.empty(), LocalRoutines.rememberReadText(true, HINDI, COMPLETE, 1, 1, false));
        assertEqual(Optional.empty(), LocalRoutines.rememberReadText(true, null, COMPLETE, 1, 1, true));
        assertEqual(Optional.empty(), LocalRoutines.rememberReadText(true, HINDI, COMPLETE, 0, 0, true));
        assertEqual(ENGLISH, LocalRoutines.ReadTextRecipe.parse("v1:read_text:en").orElseThrow().script());
        assertEqual(HINDI, LocalRoutines.ReadTextRecipe.parse("v1:read_text:hi").orElseThrow().script());
        assertEqual(ENGLISH_HINDI, LocalRoutines.ReadTextRecipe.parse("v1:read_text:en+hi").orElseThrow().script());
        for (String invalid : new String[] {null, "", "v2:read_text:en", "v1:read_text:fr",
                "v1:sign:en", "v1:searchable_pdf:en", "v1:read_text:hi:secret-title",
                "v1:read_text:en\n", "../v1:read_text:en"}) {
            assertEqual(Optional.empty(), LocalRoutines.ReadTextRecipe.parse(invalid));
        }
        System.out.println("Synthetic command and recipe cases passed: " + checked);
    }

    private LocalRoutinesProof() {}
}
