package dev.tuink.tui;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** Explicit runtime module anchors for child JVM probes that construct the real editor window. */
final class WindowProbeClasspath {
    private WindowProbeClasspath() {}

    static void addTo(Set<String> locations) throws Exception {
        for (String name : List.of(
            "dev.tuink.workbench.save.DocumentSaveWorkflow",
            "dev.tuink.workbench.jvm.recovery.RecoveryStore",
            "dev.tuiframe.explorer.Explorer",
            "dev.tuiframe.explorer.file.ExplorerFileService",
            "dev.tuink.core.SearchMatcher", "dev.tuink.language.LanguageModules",
            "dev.tuink.project.search.ProjectSearch",
            "dev.tuink.project.search.jvm.JvmSearchSources",
            "dev.tuink.project.git.RepositoryService",
            "dev.tuink.project.git.jvm.GitCliRepositoryService",
            "dev.tuink.notes.NoteDocument",
            "dev.tuink.notes.jvm.VaultScanner",
            "org.snakeyaml.engine.v2.api.LoadSettings",
            "com.github.openjson.JSONObject",
            "dev.tuink.markdown.preview.PreviewCoordinator",
            "dev.tuink.markdown.commonmark.CommonmarkMarkdownParser",
            "dev.tuink.markdown.math.builtin.BuiltinMathProvider",
            "dev.tuink.markdown.mermaid.builtin.BuiltinMermaidProvider",
            "org.commonmark.parser.Parser",
            "org.commonmark.ext.gfm.tables.TablesExtension",
            "org.commonmark.ext.gfm.strikethrough.StrikethroughExtension",
            "org.commonmark.ext.task.list.items.TaskListItemsExtension"
        )) {
            Class<?> type = Class.forName(name, false, WindowProbeClasspath.class.getClassLoader());
            locations.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        }
    }
}
