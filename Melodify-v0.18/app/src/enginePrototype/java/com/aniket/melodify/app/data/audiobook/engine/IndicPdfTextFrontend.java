package com.aniket.melodify.app.data.audiobook.engine;

import java.io.IOException;
import java.text.Normalizer;

/** Conservative first text frontend for English PDF passages and verified Bengali/Hindi output. */
final class IndicPdfTextFrontend implements IndicTrans2TextEngine.Frontend {
    @Override public String preprocessEnglish(String raw) throws IOException {
        String normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC)
            .replace("\u00ad", "")
            .replace("\u2018", "'").replace("\u2019", "'")
            .replace("\u201c", "\"").replace("\u201d", "\"")
            .replaceAll("[\\s\\p{Z}]+", " ").trim();
        if (normalized.isEmpty()) throw new IOException("The selected PDF passage has no readable text");
        // Normalize ordinary sentence endings; don't split decimal points, URLs, or names.
        return normalized.replaceAll("(?<!\\s)([.!?])(?=\\s|$)", " $1");
    }

    @Override public String postprocess(String normalizedIndic, String language) throws IOException {
        return IndicOutputScript.restore(normalizedIndic, language);
    }
}
