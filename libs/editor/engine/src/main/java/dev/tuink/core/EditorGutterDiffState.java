package dev.tuink.core;

/** Derived diff presentation for one view; source/save baselines belong to the document. */
final class EditorGutterDiffState {
    GutterDiffMode gutterDiffMode = GutterDiffMode.MYERS;
    final GutterDiffLayer saved = new GutterDiffLayer();
    final GutterDiffLayer opened = new GutterDiffLayer();
    long baselineGeneration = -1;
    long gutterDiffComputedRevision = Long.MIN_VALUE;
    long gutterDiffLastRebuildAtNanos;
    long gutterDiffLastRebuildDurationNanos;
    boolean gutterDiffPendingRebuild;
    GutterDiffWork work;
}
