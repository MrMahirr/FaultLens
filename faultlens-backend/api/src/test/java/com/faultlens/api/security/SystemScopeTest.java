package com.faultlens.api.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.common.tenant.TenantContext;
import com.tngtech.archunit.core.domain.AccessTarget.CodeUnitAccessTarget;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Who may work in the system scope, in which the database shows the rows of all projects (P11 / 8).
 * A new caller has to be added here with its reason; if it knows the project, runAs() is the answer.
 */
@AnalyzeClasses(packages = "com.faultlens", importOptions = ImportOption.DoNotIncludeTests.class)
class SystemScopeTest {
    private static final Map<String, String> SYSTEM_SCOPE = Map.of(
            "CollectorOrchestrator.reconcile", "an instance collects the sources of all projects",
            "ApiKeyService.verify", "the project of a request with a key is the key's, known after the lookup",
            "SourceProjectResolver.resolve", "finds the project of an old message by its source",
            "UserService.delete", "an account has groups in several projects, all locked before it is deleted");

    @ArchTest
    static void onlyTheseMethodsUseTheSystemScope(JavaClasses classes) {
        assertThat(callers(classes, "runAsSystem")).isEqualTo(SYSTEM_SCOPE.keySet());
    }

    /** runWithScope() takes any scope, also the system's; it only carries a scope on to another thread. */
    @ArchTest
    static void onlyTheTaskDecoratorSetsAnArbitraryScope(JavaClasses classes) {
        assertThat(callers(classes, "runWithScope")).containsExactly("TenantTaskDecorator.decorate");
    }

    /** Calls and method references from outside; ArchUnit counts what a lambda does to its method. */
    private static Set<String> callers(JavaClasses classes, String method) {
        return classes.stream()
                .filter(type -> !type.isEquivalentTo(TenantContext.class))
                .flatMap(SystemScopeTest::codeUnitAccesses)
                .filter(access -> isTenantContext(access.getTarget(), method))
                .map(access -> access.getOriginOwner().getSimpleName() + "." + access.getOrigin().getName())
                .collect(Collectors.toSet());
    }

    private static Stream<JavaCodeUnitAccess<?>> codeUnitAccesses(JavaClass type) {
        return Stream.concat(type.getMethodCallsFromSelf().stream(), type.getMethodReferencesFromSelf().stream());
    }

    private static boolean isTenantContext(CodeUnitAccessTarget target, String method) {
        return target.getOwner().isEquivalentTo(TenantContext.class) && target.getName().equals(method);
    }
}
