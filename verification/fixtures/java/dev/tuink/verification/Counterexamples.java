package dev.tuink.verification;

import java.util.*;
import java.util.function.Predicate;

/** Deterministic deletion minimization; a predicate must keep only valid, still-failing documents. */
public final class Counterexamples {
    private Counterexamples() {}
    public static List<String> minimize(List<String> input, Predicate<List<String>> fails) {
        var current = new ArrayList<>(input);
        for (int size = Math.max(1, current.size() / 2); size > 0; size /= 2) {
            for (int at = 0; at + size <= current.size() && current.size() > 1;) {
                var candidate = new ArrayList<>(current); candidate.subList(at, at + size).clear();
                if (!candidate.isEmpty() && fails.test(candidate)) current = candidate;
                else at++;
            }
        }
        return List.copyOf(current);
    }
}
