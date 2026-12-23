package org.scamguard.kids;

import com.google.mlkit.vision.text.Text;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Uses ML Kit's text blocks and lines directly; OCR already groups nearby words. */
final class MessageClusterer {
    private MessageClusterer() { }

    static List<String> cluster(Text recognized) {
        ArrayList<String> candidates = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Text.TextBlock block : recognized.getTextBlocks()) {
            addCandidate(candidates, seen, block.getText());
            for (Text.Line line : block.getLines()) addCandidate(candidates, seen, line.getText());
        }
        if (candidates.isEmpty()) addCandidate(candidates, seen, recognized.getText());
        return candidates;
    }

    private static void addCandidate(List<String> candidates, Set<String> seen, String raw) {
        if (raw == null) return;
        String text = raw.trim();
        if (text.isEmpty() || !seen.add(text.toLowerCase(Locale.ROOT))) return;
        candidates.add(text);
    }
}
