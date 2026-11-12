package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.tuink.editor.storage.DocumentFileMetadata;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TextModelLocalEditTest {
    @Test
    void abortRestoresEveryRetainedChangeAfterZeroSingleCompositeAndWrappingEdits() {
        for (int mutations : new int[] {0, 1, 2, 127, 128, 129, 300}) {
            TextModel model = seededModel();
            State before = capture(model);
            TextModel.LocalEdit edit = model.beginLocalEdit();
            for (int index = 0; index < mutations; index++) {
                model.insertChar(new Position(index % 3, 0), 'y');
            }
            edit.preparePublication();

            edit.abort();

            assertEquals(before, capture(model), "mutations: " + mutations);
        }
    }

    @Test
    void abortRestoresHistoryAcrossWholeDocumentReplacementAndSubsequentEdits() {
        for (int precedingMutations : new int[] {0, 1, 2, 130}) {
            TextModel model = seededModel();
            State before = capture(model);
            TextModel.LocalEdit edit = model.beginLocalEdit();
            for (int index = 0; index < precedingMutations; index++) {
                model.insertChar(new Position(index % 3, 0), 'y');
            }
            model.replaceLines(List.of("replacement", "last"));
            model.insertNewline(new Position(1, 2));
            edit.preparePublication();

            edit.abort();

            assertEquals(before, capture(model), "preceding mutations: " + precedingMutations);
        }
    }

    @Test
    void aLaterAbortedEditPreservesAlreadyPublishedChanges() {
        for (int mutations : new int[] {1, 2, 129}) {
            TextModel model = seededModel();
            TextModel.LocalEdit accepted = model.beginLocalEdit();
            for (int index = 0; index < mutations; index++) {
                model.insertChar(new Position(index % 3, 0), 'y');
            }
            State prepared = capture(model);
            accepted.preparePublication();
            accepted.publish();
            assertEquals(prepared, capture(model));

            TextModel.LocalEdit aborted = model.beginLocalEdit();
            model.insertChar(new Position(0, 0), 'z');
            aborted.abort();

            assertEquals(prepared, capture(model), "published mutations: " + mutations);
        }
    }

    private static TextModel seededModel() {
        TextModel model = new TextModel(new SimpleLineBuffer());
        model.replaceLines(List.of("first", "middle", "last"));
        for (int index = 0; index < 260; index++) {
            model.insertChar(new Position(index % 3, 0), 'x');
        }
        return model;
    }

    private static State capture(TextModel model) {
        List<ObservedChange> changes = new ArrayList<>();
        for (long revision = model.revision() - 130; revision <= model.revision() + 1; revision++) {
            changes.add(new ObservedChange(model.firstChangedLineSince(revision), model.lineChangesSince(revision)));
        }
        return new State(model.revision(), model.contentEpoch(), model.snapshotLines(), model.fileMetadata(), changes);
    }

    private record ObservedChange(int firstLine, List<TextModel.LineChange> changes) {}
    private record State(long revision, long epoch, List<String> lines, DocumentFileMetadata metadata,
                         List<ObservedChange> changes) {}
}
