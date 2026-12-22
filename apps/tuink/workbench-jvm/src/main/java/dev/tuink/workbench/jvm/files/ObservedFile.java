package dev.tuink.workbench.jvm.files;

import dev.tuink.editor.session.document.DocumentIoCoordinator;
import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.editor.session.document.FrozenDocumentSession;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.nio.file.Path;
import java.util.Objects;

/** Owner-side identity of a file check. Workers receive only detached read inputs. */
public record ObservedFile(DocumentSaveSubject subject, ResourceBinding expected, long generation, Path path) {
    public ObservedFile {
        Objects.requireNonNull(subject);
        Objects.requireNonNull(expected);
        Objects.requireNonNull(path);
    }

    /** Explicit updates may also target a new file. Passive observers only track existing files. */
    public static ObservedFile capture(DocumentSaveSubject subject) {
        if (!idle(subject)) return null;
        var binding = subject.binding();
        if (binding.resource() == null || !(binding.resource().storage() instanceof JvmDocumentStorage)) return null;
        return new ObservedFile(subject, binding, generation(subject), JvmDocumentStorage.pathOf(binding.resource()));
    }

    static ObservedFile existing(DocumentSaveSubject subject) {
        var file = capture(subject);
        return file != null && file.expected.disposition() == SaveDisposition.REPLACE_EXISTING ? file : null;
    }

    static boolean idle(DocumentSaveSubject subject) {
        return subject != null && subject.isOwnerThread() && !subject.io().busy()
            && subject.io().state() != DocumentIoCoordinator.State.STOPPED;
    }

    public static long generation(DocumentSaveSubject subject) {
        if (subject instanceof EditorDocumentSession live) return live.status().recoveryRevision();
        if (subject instanceof FrozenDocumentSession frozen) return frozen.generation();
        throw new IllegalArgumentException("Unsupported document subject");
    }

    boolean sameAs(ObservedFile other) {
        return other != null && subject == other.subject && expected.equals(other.expected)
            && generation == other.generation && path.equals(other.path);
    }

    boolean currentBinding() {
        if (!idle(subject)) return false;
        var current = subject.binding();
        return expected.equals(current) && path.equals(JvmDocumentStorage.pathOf(current.resource()));
    }

    boolean current() {
        return currentBinding() && generation == generation(subject);
    }
}
