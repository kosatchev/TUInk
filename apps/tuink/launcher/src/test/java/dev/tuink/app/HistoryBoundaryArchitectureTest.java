package dev.tuink.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class HistoryBoundaryArchitectureTest {
    @Test void neutralHistoryAndComparisonDoNotDependOnGitOrTerminalControls() {
        var classes = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("dev.tuink.editor.diff", "dev.tuink.workbench.history");
        noClasses().that().haveNameNotMatching("dev\\.tuink\\.workbench\\.history\\.GitFileHistorySource(?:\\$.*)?")
            .should().dependOnClassesThat().resideInAnyPackage("dev.tuink.project.git..", "dev.tuink.tui..", "dev.tuiframe..")
            .check(classes);
    }
}
