package dev.tuink.editor.language;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.TextReadOperation;
import java.io.IOException;
import java.util.Map;
import java.util.Objects;

/**
 * Worker-owned admission for one immutable source, including validation of the complete candidate.
 * COMPLETE certifies supported encountered contexts and a complete edit comparator, not merely EOF.
 * Storage failures and cancellation propagate to the worker; they are not syntax classifications.
 */
public record IndentationAssessment(Status status, String explanation, Map<Integer, PrefixAnchor> prefixes,
                                    Validator validator) {
    public enum Status { COMPLETE, UNSUPPORTED, INVALID, LIMITED }
    /** A container beginning after a syntax marker retains that fixed offset when its owner moves. */
    public record PrefixAnchor(int ownerLine, int columns) {
        public PrefixAnchor { if (ownerLine < 0 || columns < 0) throw new IllegalArgumentException("Invalid prefix anchor"); }
    }
    @FunctionalInterface public interface Validator {
        void validate(ImmutableLineSource candidate, TextReadOperation operation) throws IOException;
    }
    public IndentationAssessment {
        Objects.requireNonNull(status); Objects.requireNonNull(explanation);
        prefixes = Map.copyOf(prefixes);
        if (status == Status.COMPLETE) Objects.requireNonNull(validator);
        else if (validator != null || !prefixes.isEmpty()) throw new IllegalArgumentException("Incomplete admission has no edit plan");
    }
    public static IndentationAssessment complete(Map<Integer, PrefixAnchor> prefixes, Validator validator) {
        return new IndentationAssessment(Status.COMPLETE, "", prefixes, validator);
    }
    public static IndentationAssessment refused(Status status, String reason) {
        if (status == Status.COMPLETE) throw new IllegalArgumentException("A refusal must be incomplete");
        return new IndentationAssessment(status, reason, Map.of(), null);
    }
    public void requireComplete() throws IOException {
        if (status != Status.COMPLETE) throw new IOException(explanation);
    }
    public void validate(ImmutableLineSource candidate, TextReadOperation operation) throws IOException {
        requireComplete(); operation.checkCancelled(); validator.validate(candidate, operation); operation.checkCancelled();
    }
}
