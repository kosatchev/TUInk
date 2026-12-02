package dev.tuink.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class WorkbenchBoundaryArchitectureTest {
    @Test void sharedApplicationWorkflowsDependOnlyOnJavaAndEditorContracts() {
        var production = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("dev.tuink.workbench");
        classes().that().resideInAPackage("dev.tuink.workbench..")
            .and().resideOutsideOfPackage("dev.tuink.workbench.jvm..")
            .should().onlyDependOnClassesThat().resideInAnyPackage("java..", "dev.tuink.editor..", "dev.tuink.project.git..",
                "dev.tuink.notes..", "dev.tuink.markdown..", "dev.tuink.workbench..")
            .because("TUI and future frontends must execute the same application decisions without frontend or platform adapters")
            .check(production);
        noClasses().that().resideInAPackage("dev.tuink.workbench..")
            .and().resideOutsideOfPackage("dev.tuink.workbench.jvm..")
            .should().dependOnClassesThat().resideInAnyPackage("java.nio.file..", "java.nio.channels..", "java.lang.foreign..",
                "dev.tuink.workbench.jvm..", "dev.tuink.notes.jvm..", "dev.tuink.storage.jvm..")
            .because("resource providers own filesystem access")
            .check(production);
    }

    @Test void platformApplicationWorkflowsCannotAcquireFrontendTypes() {
        var production = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("dev.tuink.workbench.jvm");
        classes().that().resideInAPackage("dev.tuink.workbench.jvm..")
            .should().onlyDependOnClassesThat().resideInAnyPackage("java..", "dev.tuink.workbench..", "dev.tuink.editor..",
                "dev.tuink.core..", "dev.tuink.storage.jvm..", "dev.tuink.project..", "dev.tuink.notes..", "dev.tuiframe.explorer.file..")
            .because("JVM workflows can access storage providers but cannot depend on terminal controls, rendering or windows")
            .check(production);
    }
}
