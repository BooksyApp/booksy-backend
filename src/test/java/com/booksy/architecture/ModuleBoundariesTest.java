package com.booksy.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

/**
 * Enforces module boundaries: a module may not depend on another module's internals.
 *
 * The one permitted cross-module dependency is a module's published {@code api}
 * package ({@code com.booksy.<module>.api..}) — the surface introduced for #67.
 * Everything else in another module (service, repository, model, controller, dto,
 * config, exception) is off-limits. The platform kernel ({@code com.booksy.platform..})
 * and third-party libraries are always allowed.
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
            "invitation",
            "growth",
            "subscription",
            "support",
            "messaging",
            "integration",
            "reports",
            "looks",
            "moderation"
    );

    @Test
    void modulesShouldOnlyDependOnOtherModulesViaTheirApiPackage() {
        JavaClasses imported = new ClassFileImporter().importPackages("com.booksy");

        for (String module : MODULES) {
            List<String> otherModulePackages = MODULES.stream()
                    .filter(m -> !m.equals(module))
                    .map(m -> "com.booksy." + m + "..")
                    .collect(Collectors.toList());
            List<String> otherModuleApiPackages = MODULES.stream()
                    .filter(m -> !m.equals(module))
                    .map(m -> "com.booksy." + m + ".api..")
                    .collect(Collectors.toList());

            ArchRule rule = noClasses()
                    .that().resideInAPackage("com.booksy." + module + "..")
                    .should().dependOnClassesThat(
                            JavaClass.Predicates.resideInAnyPackage(otherModulePackages.toArray(new String[0]))
                                    .and(JavaClass.Predicates.resideOutsideOfPackages(
                                            otherModuleApiPackages.toArray(new String[0])))
                                    .as("another module's non-api internals"));

            rule.check(imported);
        }
    }

    /**
     * The published {@code api} packages are the cross-module contract, so they must
     * stay framework-free: plain interfaces + records, no Spring, no persistence, no
     * other module. (The {@code *ApiImpl} classes that wire them to Spring live in each
     * module's {@code service} package, not here.)
     */
    @Test
    void apiPackagesAreFrameworkFreeContracts() {
        JavaClasses imported = new ClassFileImporter().importPackages("com.booksy");

        noClasses()
                .that().resideInAPackage("com.booksy..api..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework..",
                        "jakarta.persistence..",
                        "com.booksy..service..",
                        "com.booksy..repository..",
                        "com.booksy..model..")
                .as("api packages must be plain contract types")
                .check(imported);
    }
}
