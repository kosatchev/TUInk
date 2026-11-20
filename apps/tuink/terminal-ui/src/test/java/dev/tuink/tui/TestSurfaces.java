package dev.tuink.tui;

import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.language.LanguageId;

/** Explicit capabilities for isolated menu/dispatcher tests without a workspace. */
final class TestSurfaces {
    private TestSurfaces() {}

    static ActiveSurface.Kind[] documentKinds() {
        return new ActiveSurface.Kind[] { ActiveSurface.Kind.SOURCE, ActiveSurface.Kind.LIVE_PREVIEW, ActiveSurface.Kind.FROZEN_PREVIEW };
    }

    static ActiveSurface source(boolean reading) {
        return new ActiveSurface(new PresentationId("isolated-source"), ActiveSurface.Kind.SOURCE,
            ActiveSurface.Focus.CONTENT, ActiveSurface.ModalScope.NONE, reading, false, false, true, true, false, LanguageId.MARKDOWN);
    }

    static ActiveSurface source(UiSessionState preferences) {
        return new ActiveSurface(new PresentationId("isolated-source"), ActiveSurface.Kind.SOURCE,
            ActiveSurface.Focus.CONTENT, ActiveSurface.ModalScope.NONE, preferences.readingModeSetting,
            false, false, true, true, preferences.wrapLinesSetting, LanguageId.MARKDOWN);
    }
}
