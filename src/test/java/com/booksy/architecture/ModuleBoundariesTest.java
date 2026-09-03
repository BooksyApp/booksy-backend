package com.booksy.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * ArchUnit test enforcing module boundaries: each module must not depend on the internals of other modules.
 * Access to the platform kernel (com.booksy.platform..) and JDK/third-party libs is allowed.
 */
public class ModuleBoundariesTest {

    private static final List<String> MODULES = Arrays.asList(
            "auth",
            "booking",
            "catalog",
            "staff",
            "hours",
            "timeoff",
            "business",
            "notification",
            "payment",
            "invitation"
    );

    @Test
    void modulesShouldNotDependOnOtherModuleInternals() {
        JavaClasses imported = new ClassFileImporter().importPackages("com.booksy");

        for (String module : MODULES) {
            List<String> forbidden = MODULES.stream()
                    .filter(m -> !m.equals(module))
                    .map(m -> "com.booksy." + m + "..")
                    .collect(Collectors.toList());

            // Allow access to platform kernel and well-known frameworks by omitting them from forbidden list
            String modulePackage = "com.booksy." + module + "..";

            ArchRule rule = noClasses()
                    .that().resideInAPackage(modulePackage)
                    .should().dependOnClassesThat().resideInAnyPackage(forbidden.toArray(new String[0]));

            rule.check(imported);
        }
    }
}
