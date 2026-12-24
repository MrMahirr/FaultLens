package com.faultlens.api.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.config.TenantAwareDataSource;
import com.faultlens.common.tenant.TenantContext;
import com.tngtech.archunit.core.domain.AccessTarget.CodeUnitAccessTarget;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import java.util.HashSet;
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
            "AccountGroupLocks.lockGroupsOf", "an account has groups in several projects, all locked before it is deleted",
            "AccountNameScrubber.replaceStoredNames", "a deleted account's former name is stored in all projects",
            "QuotaService.sourcesOf", "the sources of a workspace in all its projects count against its limit",
            "SecretReencryptionJob.reencryptLogSourcesBatch", "re-encrypts stored secrets in log_sources across all projects on startup and key rotation",
            "WorkspaceCatalog.disableWorkspaceSources", "soft-deleting a workspace disables all of its sources across all its projects in one transaction");

    @ArchTest
    static void onlyTheseMethodsUseTheSystemScope(JavaClasses classes) {
        Set<String> callers = new HashSet<>(callers(classes, TenantContext.class, "runAsSystem"));
        callers.addAll(callers(classes, TenantAwareDataSource.class, "queryAsSystemInTransaction"));
        assertThat(callers).isEqualTo(SYSTEM_SCOPE.keySet());
    }

    /**
     * runWithScope() takes any scope, also the system's; only TenantContext.runAs (internal
     * delegate) and TenantTaskDecorator.decorate (carries a scope to another thread) may call it.
     */
    @ArchTest
    static void onlyTheTaskDecoratorSetsAnArbitraryScope(JavaClasses classes) {
        assertThat(callers(classes, TenantContext.class, "runWithScope"))
                .containsExactlyInAnyOrder("TenantContext.runAs", "TenantTaskDecorator.decorate");
    }

    /** Every call and method reference, including self-calls; ArchUnit counts what a lambda does to its method. */
    private static Set<String> callers(JavaClasses classes, Class<?> owner, String method) {
        return classes.stream()
                .flatMap(SystemScopeTest::codeUnitAccesses)
                .filter(access -> isTarget(access.getTarget(), owner, method))
                .map(access -> access.getOriginOwner().getSimpleName() + "." + access.getOrigin().getName())
                .collect(Collectors.toSet());
    }

    private static Stream<JavaCodeUnitAccess<?>> codeUnitAccesses(JavaClass type) {
        return Stream.concat(type.getMethodCallsFromSelf().stream(), type.getMethodReferencesFromSelf().stream());
    }

    private static boolean isTarget(CodeUnitAccessTarget target, Class<?> owner, String method) {
        return target.getOwner().isEquivalentTo(owner) && target.getName().equals(method);
    }
}
