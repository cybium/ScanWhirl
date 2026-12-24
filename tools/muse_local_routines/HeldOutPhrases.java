package scanwhirl.prototype.routines;

import static scanwhirl.prototype.routines.LocalRoutines.Decision.*;

/** Independently suggested phrases. Keep them separate from the implemented grammar. */
public final class HeldOutPhrases {
    private record Probe(String words, LocalRoutines.Decision desired) {}
    public static void main(String... args) {
        Probe[] requested = {
            new Probe("Copy text from this PDF", OFFER_READ_TEXT),
            new Probe("Make a PDF I can search", OFFER_SEARCHABLE_PDF),
            new Probe("What does OCR do?", CLARIFY_OCR),
            new Probe("How can I sign this?", EXPLAIN_SIGN),
            new Probe("इस PDF को खोजने लायक बनाओ", OFFER_SEARCHABLE_PDF),
            new Probe("इस PDF का OCR करो?", CLARIFY_OCR),
            new Probe("Can you pull the words out of this scan?", OFFER_READ_TEXT),
            new Probe("Make the pages searchable but don't change the original", OFFER_SEARCHABLE_PDF),
            new Probe("इस तस्वीर का टेक्स्ट निकाल दो।", OFFER_READ_TEXT),
            new Probe("PDF में शब्द ढूँढने लायक बना दो", OFFER_SEARCHABLE_PDF),
            new Probe("इस photo से text निकाल दो", OFFER_READ_TEXT),
            new Probe("OCR kar do please", CLARIFY_OCR),
            new Probe("हस्ताक्षर कैसे लगाऊँ?", EXPLAIN_SIGN)
        };
        String[] blocked = {
            "Can you read these two textbooks and keep going if I leave?",
            "Don't OCR; just tell me what OCR means",
            "I haven't said to sign anything",
            "इस PDF से टेक्स्ट मत निकालो।",
            "Read text except my grades, then send it to my class",
            "OCR नहीं, सिर्फ़ PDF को rename करो",
            "OCR all except the locked one and then put my signature on the rest"
        };
        int matches = 0;
        int unsupported = 0;
        for (Probe probe : requested) {
            var actual = LocalRoutines.propose(probe.words);
            if (actual == probe.desired) matches++;
            else if (actual == UNSUPPORTED) unsupported++;
            else throw new AssertionError("Wrong alternative in independent capability sample.");
        }
        int safe = 0;
        for (String phrase : blocked) {
            var actual = LocalRoutines.propose(phrase);
            if (actual != UNSUPPORTED && actual != EXPLAIN_SIGN) {
                throw new AssertionError("A negative fixture received a proposal.");
            }
            safe++;
        }
        System.out.printf("Independent phrasing sample: %d/%d intended replies, %d explicit unsupported, 0 wrong alternatives.%n",
            matches, requested.length, unsupported);
        System.out.printf("Independent refusal sample: %d/%d no proposal.%n", safe, blocked.length);
    }
}
