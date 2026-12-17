package dev.pocket.cli;
// Adapted from hachimia (Apache-2.0): retain only grapheme-aware clipping.
final class StreamRevealText {
    private static final int MAX_CLUSTER_EXTEND = 16;
    public static int safeCutIndex(String text, int targetLen) {
        if (text == null || text.isEmpty() || targetLen <= 0) return 0;
        int len = text.length();
        if (targetLen >= len) return len;
        int cut = targetLen;
        int limit = Math.min(len, cut + MAX_CLUSTER_EXTEND);
        if (text.charAt(cut - 1) == '\r' && text.charAt(cut) == '\n') {
            cut++;
        } else if (Character.isHighSurrogate(text.charAt(cut - 1)) && Character.isLowSurrogate(text.charAt(cut))) {
            cut++;
        } else {
            // 若 targetLen 恰好落在 ZWJ（U+200D）之后，吞并其粘连的后续非换行码点，避免劈断家庭/职业等 ZWJ 表情簇
            while (cut < limit && text.charAt(cut - 1) == '\u200D') {
                int nextCp = Character.codePointAt(text, cut);
                if (nextCp == '\r' || nextCp == '\n') break;
                cut += Character.charCount(nextCp);
            }
        }
        while (cut < limit) {
            int cp = Character.codePointAt(text, cut);
            int cpLen = Character.charCount(cp);
            if (isExtendingClusterCp(cp)) {
                cut += cpLen;
                continue;
            }
            if (cp == 0x200D) {
                cut += cpLen;
                if (cut < limit) {
                    int joinedCp = Character.codePointAt(text, cut);
                    if (joinedCp != '\r' && joinedCp != '\n') cut += Character.charCount(joinedCp);
                }
                continue;
            }
            if (isRegionalIndicator(cp) && hasOddLeadingRegionalIndicators(text, cut)) {
                cut += cpLen;
                continue;
            }
            break;
        }
        if (cut < len && cut > 0 && text.charAt(cut - 1) == '\r' && text.charAt(cut) == '\n') cut++;
        return Math.min(len, cut);
    }

    private static boolean isExtendingClusterCp(int cp) {
        int type = Character.getType(cp);
        if (type == Character.NON_SPACING_MARK
            || type == Character.COMBINING_SPACING_MARK
            || type == Character.ENCLOSING_MARK) return true;
        return (cp >= 0xFE00 && cp <= 0xFE0F)
            || (cp >= 0xE0020 && cp <= 0xE007F)
            || (cp >= 0xE0100 && cp <= 0xE01EF)
            || (cp >= 0x1F3FB && cp <= 0x1F3FF);
    }

    private static boolean isRegionalIndicator(int cp) { return cp >= 0x1F1E6 && cp <= 0x1F1FF; }

    private static boolean hasOddLeadingRegionalIndicators(String text, int pos) {
        int count = 0;
        for (int idx = pos; idx > 0; ) {
            int prevCp = Character.codePointBefore(text, idx);
            if (!isRegionalIndicator(prevCp)) break;
            count++;
            idx -= Character.charCount(prevCp);
        }
        return (count & 1) == 1;
    }
}
