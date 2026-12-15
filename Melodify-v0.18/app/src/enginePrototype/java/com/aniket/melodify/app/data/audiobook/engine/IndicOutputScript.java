package com.aniket.melodify.app.data.audiobook.engine;

import java.io.IOException;
import java.text.Normalizer;

/** Restore the requested script after IndicTrans2's shared-script decoder. */
final class IndicOutputScript {
    private IndicOutputScript() {}

    static String restore(String normalized, String target) throws IOException {
        if (!target.equals("bn") && !target.equals("hi")) throw new IOException("Unverified Indic script");
        StringBuilder text = new StringBuilder(normalized.length());
        boolean nativeLetter = false;
        for (int i = 0; i < normalized.length();) {
            int cp = normalized.codePointAt(i);
            i += Character.charCount(cp);
            // Bengali and Devanagari share offsets for their standard
            // letters, marks, and digits. Danda is shared punctuation.
            if (target.equals("bn") && cp >= 0x0900 && cp <= 0x097f && cp != 0x0964 && cp != 0x0965) {
                int bn = cp + 0x80;
                if (!Character.isDefined(bn)) throw new IOException("Unsupported Bengali script character");
                cp = bn;
            }
            if (Character.isLetter(cp) && (target.equals("bn") ? cp >= 0x0980 && cp <= 0x09ff
                    : cp >= 0x0900 && cp <= 0x097f)) nativeLetter = true;
            text.appendCodePoint(cp);
        }
        if (!nativeLetter) throw new IOException("Indic translation has no text in the requested script");
        return Normalizer.normalize(text, Normalizer.Form.NFC).strip();
    }
}
