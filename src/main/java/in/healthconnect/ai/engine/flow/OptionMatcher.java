package in.healthconnect.ai.engine.flow;

import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import in.healthconnect.ai.intent.flow.value.ValueType;
import in.healthconnect.ai.support.DateResolver;
import in.healthconnect.ai.support.TimeResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Matches a user's free-text value against a SELECT step's options, tolerant of format (12h vs 24h time,
 * date wording) and spelling. Returns EXACT (one match), AMBIGUOUS (several), or NONE. Never invents an id.
 */
@Component
@RequiredArgsConstructor
public class OptionMatcher {

    private final TimeResolver timeResolver;
    private final DateResolver dateResolver;

    // Resolve a raw value to a single option, a set of candidates, or nothing.
    public MatchResult match(String rawInput, List<OptionItem> options, ValueType type) {
        if (rawInput == null || rawInput.isBlank() || options == null || options.isEmpty()) {
            return MatchResult.none();
        }
        String needle = normalize(rawInput, type);
        if (needle.isBlank()) {
            return MatchResult.none();
        }
        List<OptionItem> exact = exactMatches(needle, options, type);
        if (!exact.isEmpty()) {
            return exact.size() == 1 ? MatchResult.exact(exact.get(0)) : MatchResult.ambiguous(exact);
        }
        // Contains / spelling tolerance is only safe for free-text names; for a canonical time/date a
        // one-character difference is a different value, not a typo, so typed values are exact-match only.
        if (!isFuzzyType(type)) {
            return MatchResult.none();
        }
        OptionItem contains = singleContains(needle, options, type);
        if (contains != null) {
            return MatchResult.exact(contains);
        }
        OptionItem fuzzy = bestFuzzy(needle, options, type);
        return fuzzy != null ? MatchResult.exact(fuzzy) : MatchResult.none();
    }

    private static boolean isFuzzyType(ValueType type) {
        return type == null || type == ValueType.STRING;
    }

    private List<OptionItem> exactMatches(String needle, List<OptionItem> options, ValueType type) {
        List<OptionItem> hits = new ArrayList<>();
        for (OptionItem o : options) {
            if (needle.equals(normalize(o.id(), type)) || needle.equals(normalize(o.matchText(), type))) {
                hits.add(o);
            }
        }
        return hits;
    }

    // A substring hit counts only when exactly one option matches (otherwise it is ambiguous, not a pick).
    private OptionItem singleContains(String needle, List<OptionItem> options, ValueType type) {
        OptionItem hit = null;
        int count = 0;
        for (OptionItem o : options) {
            if (contains(normalize(o.id(), type), needle) || contains(normalize(o.matchText(), type), needle)) {
                hit = o;
                count++;
            }
        }
        return count == 1 ? hit : null;
    }

    // Closest option by edit distance, accepted only when clearly within threshold and not a tie.
    private OptionItem bestFuzzy(String needle, List<OptionItem> options, ValueType type) {
        OptionItem best = null;
        int bestDist = Integer.MAX_VALUE;
        int secondDist = Integer.MAX_VALUE;
        for (OptionItem o : options) {
            int d = Math.min(distance(needle, normalize(o.id(), type)), distance(needle, normalize(o.matchText(), type)));
            if (d < bestDist) {
                secondDist = bestDist;
                bestDist = d;
                best = o;
            } else if (d < secondDist) {
                secondDist = d;
            }
        }
        int threshold = Math.max(2, needle.length() / 3);
        return (best != null && bestDist <= threshold && bestDist < secondDist) ? best : null;
    }

    // Canonical form for comparison: time/date resolved to their standard shape, else lower-cased text.
    private String normalize(String value, ValueType type) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (type == ValueType.TIME) {
            String resolved = timeResolver.resolve(trimmed);
            if (resolved != null) {
                return resolved;
            }
        } else if (type == ValueType.DATE) {
            String resolved = dateResolver.resolve(trimmed);
            if (resolved != null) {
                return resolved;
            }
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    private static boolean contains(String haystack, String needle) {
        return !haystack.isBlank() && !needle.isBlank()
                && (haystack.contains(needle) || needle.contains(haystack));
    }

    private static int distance(String a, String b) {
        int n = a.length();
        int m = b.length();
        if (n == 0) {
            return m;
        }
        if (m == 0) {
            return n;
        }
        int[] prev = new int[m + 1];
        int[] cur = new int[m + 1];
        for (int j = 0; j <= m; j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= n; i++) {
            cur[0] = i;
            for (int j = 1; j <= m; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev;
            prev = cur;
            cur = tmp;
        }
        return prev[m];
    }

    // Outcome of a match: a single option (EXACT), several candidates (AMBIGUOUS), or nothing (NONE).
    public record MatchResult(Outcome outcome, OptionItem option, List<OptionItem> candidates) {

        public enum Outcome {
            EXACT,
            AMBIGUOUS,
            NONE
        }

        static MatchResult exact(OptionItem option) {
            return new MatchResult(Outcome.EXACT, option, List.of(option));
        }

        static MatchResult ambiguous(List<OptionItem> candidates) {
            return new MatchResult(Outcome.AMBIGUOUS, null, List.copyOf(candidates));
        }

        static MatchResult none() {
            return new MatchResult(Outcome.NONE, null, List.of());
        }
    }
}
