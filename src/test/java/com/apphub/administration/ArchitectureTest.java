package com.apphub.administration;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class ArchitectureTest {
    private static JavaClasses classes;

    @BeforeAll
    static void load() {
        classes = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS).importPackages("com.apphub.administration");
    }

    @Test
    void domainHasNoFrameworkOrOuterLayerDependencies() {
        noClasses().that().resideInAPackage("..domain..").should().dependOnClassesThat()
            .resideInAnyPackage("org.springframework..", "..application..", "..adapters..", "..configuration..", "jakarta.servlet..", "com.fasterxml..")
            .check(classes);
    }

    @Test
    void applicationDoesNotDependOnSpringOrAdapters() {
        noClasses().that().resideInAPackage("..application..").should().dependOnClassesThat()
            .resideInAnyPackage("org.springframework..", "..adapters..", "..configuration..", "jakarta.servlet..", "java.sql..", "javax.sql..")
            .check(classes);
    }

    @Test
    void inboundAndOutboundAdaptersAreIndependent() {
        noClasses().that().resideInAPackage("..adapters.in..").should().dependOnClassesThat().resideInAPackage("..adapters.out..").check(classes);
        noClasses().that().resideInAPackage("..adapters.out..").should().dependOnClassesThat().resideInAPackage("..adapters.in..").check(classes);
    }

    @Test
    void nothingDependsOnTheCompositionRoot() {
        noClasses().that().resideOutsideOfPackage("..configuration..").should().dependOnClassesThat().resideInAPackage("..configuration..").check(classes);
    }

    @Test
    void noDockerCliOrProcessExecution() {
        noClasses().should().dependOnClassesThat().haveFullyQualifiedName("java.lang.ProcessBuilder")
            .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.Runtime").check(classes);
    }
}
