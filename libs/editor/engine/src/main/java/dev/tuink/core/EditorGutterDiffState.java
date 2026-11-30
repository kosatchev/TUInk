package dev.tuink.core;

import dev.tuink.editor.diff.LineEdit;
import java.util.List;

/** Derived diff presentation for one view; source/save baselines belong to the document. */
final class EditorGutterDiffState {
    GutterDiffMode gutterDiffMode = GutterDiffMode.MYERS;
    final GutterDiffLayer saved = new GutterDiffLayer();
    final GutterDiffLayer opened = new GutterDiffLayer();
    boolean repository;
    List<String> headLines;
    GutterDiffWork.Committed committed;
    List<LineEdit> bufferEdits = List.of();
    long baselineGeneration = -1;
    long gutterDiffComputedRevision = Long.MIN_VALUE;
    long exactObservedRevision = Long.MIN_VALUE;
    long exactRefreshAtNanos;
    long gutterDiffLastRebuildAtNanos;
    long gutterDiffLastRebuildDurationNanos;
    boolean gutterDiffPendingRebuild;
    GutterDiffWork work;
}
