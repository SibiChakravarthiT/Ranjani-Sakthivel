package com.company.invoiceagent.ai;

/**
 * Shared post-processing helpers for raw LLM text responses.
 */
public final class JsonResponseUtils {
    private JsonResponseUtils() {
    }

    /** Strips a leading/trailing markdown code fence (e.g. ```json ... ```) if present. */
    public static String stripMarkdownCodeFences(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            if (firstNewline > 0) {
                trimmed = trimmed.substring(firstNewline + 1);
            }
            if (trimmed.endsWith("```")) {
                trimmed = trimmed.substring(0, trimmed.length() - 3).trim();
            }
        }
        return trimmed;
    }
}
