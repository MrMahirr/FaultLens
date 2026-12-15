package com.faultlens.api.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.analyzer.model.Analysis;
import com.faultlens.analyzer.repository.AnalysisRepository;
import jakarta.persistence.Table;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.core.support.DefaultRepositoryMetadata;
import org.springframework.data.repository.query.Param;
import org.springframework.data.repository.query.parser.Part;
import org.springframework.data.repository.query.parser.PartTree;

/**
 * Every repository method on project data names the project (P11 / 7). A method that forgets it
 * works in every test with one project and shows one customer the data of another.
 *
 * <p>Inherited methods count: a repository that becomes a {@link JpaRepository} gets findAll(),
 * findById() and deleteAll(), and fails here.
 *
 * <p>Only Spring Data repositories are checked. SQL through JdbcTemplate or EntityManager is not seen
 * by this test, and of a {@link Query} only that it uses the parameter, not how: what they filter is
 * covered by review and ProjectQueryIsolationIT.
 */
class ProjectRepositoryArchitectureTest {
    /** Project data that is read through a repository (comments and events are plain SQL). */
    private static final List<String> TABLES = List.of("alarm_rules", "alarms", "analyses", "api_keys", "deployments",
            "log_entries_scoped", "log_groups", "log_sources");

    /** Methods without a project on purpose, each with its reason. Full signatures, so an overload is not excused as well. */
    private static final Map<String, String> WITHOUT_PROJECT = Map.ofEntries(
            Map.entry("AlarmRepository.save(Alarm)", "writes the project set on the entity; see ProjectMoveGuard"),
            Map.entry("AlarmRuleRepository.save(AlarmRule)", "writes the project set on the entity; see ProjectMoveGuard"),
            Map.entry("AnalysisRepository.save(Analysis)", "writes the project set on the entity; see ProjectMoveGuard"),
            Map.entry("ApiKeyRepository.save(ApiKey)", "writes the project set on the entity; see ProjectMoveGuard"),
            Map.entry("DeploymentRepository.save(Deployment)", "writes the project set on the entity; see ProjectMoveGuard"),
            Map.entry("LogEntryRepository.saveAll(Iterable)", "writes the project set on each entity"),
            Map.entry("LogSourceRepository.save(LogSource)", "writes the project set on the entity; see ProjectMoveGuard"),
            Map.entry("ApiKeyRepository.findByPrefix(String)", "authentication: the key says which project it is"),
            Map.entry("ApiKeyRepository.markUsed(Long, Instant, String)", "authentication: the key that was just verified"),
            Map.entry("LogSourceRepository.findByEnabledTrue()", "the collector runs the sources of all projects"),
            Map.entry("LogSourceRepository.touchLastSeenAt(Long, Instant)", "collector health of a source it runs"),
            Map.entry("LogSourceRepository.updateStatus(Long, String, String)", "collector health of a source it runs"),
            Map.entry("LogSourceRepository.recordError(Long, String, Instant, String)", "collector health of a source it runs"));

    @Test
    void everyTableOfAProjectIsCovered() {
        assertThat(projectRepositories().keySet()).containsExactlyElementsOf(TABLES);
    }

    @Test
    void everyMethodNamesTheProject() {
        var offenders = new TreeSet<String>();
        allProjectRepositories().forEach(repository -> methods(repository)
                .filter(method -> !WITHOUT_PROJECT.containsKey(signature(repository, method)))
                .filter(method -> !namesTheProject(repository, method))
                .forEach(method -> offenders.add(signature(repository, method))));

        assertThat(offenders).as("repository methods that reach the rows of all projects").isEmpty();
    }

    @Test
    void theExceptionsStillExist() {
        var existing = allProjectRepositories()
                .flatMap(repository -> methods(repository).map(method -> signature(repository, method)))
                .collect(Collectors.toSet());

        assertThat(existing).containsAll(WITHOUT_PROJECT.keySet());
    }

    /** The check itself: it must see what it is here for. */
    @Test
    void aQueryWithoutTheProjectIsFound() {
        assertThat(methods(Careless.class).filter(method -> !namesTheProject(Careless.class, method)).map(Method::getName))
                .contains("findById", "findAll", "deleteAll", "findByLogGroupId", "unusedParameter", "unusedInTheCount",
                        "findByIdOrProjectId", "findByProjectIdAndIdOrLogGroupId", "findByProjectIdNot",
                        "findByIdOrderByProjectId")
                .doesNotContain("findByProjectIdAndLogGroupId", "findByProjectIdAndIdOrProjectIdAndLogGroupId");
    }

    /** A second repository on a table must not hide the first one. */
    @Test
    void everyRepositoryOfATableIsChecked() {
        assertThat(repositoriesByTable(List.of(Careless.class, AnalysisRepository.class)))
                .containsExactly(Map.entry("analyses", List.of(Careless.class, AnalysisRepository.class)));
    }

    /** An exception is for one method, not for everything with its name. */
    @Test
    void overloadsHaveDifferentSignatures() {
        assertThat(methods(Careless.class).map(method -> signature(Careless.class, method)))
                .contains("Careless.findByProjectIdNot(Long)", "Careless.findByProjectIdNot(Long, Sort)");
    }

    private interface Careless extends JpaRepository<Analysis, Long> {
        List<?> findByLogGroupId(Long logGroupId);

        List<?> findByProjectIdAndLogGroupId(Long projectId, Long logGroupId);

        List<?> findByProjectIdAndIdOrProjectIdAndLogGroupId(Long projectId, Long id, Long sameProjectId, Long logGroupId);

        List<?> findByIdOrProjectId(Long id, Long projectId);

        List<?> findByProjectIdAndIdOrLogGroupId(Long projectId, Long id, Long logGroupId);

        List<?> findByProjectIdNot(Long projectId);

        List<?> findByProjectIdNot(Long projectId, Sort sort);

        List<?> findByIdOrderByProjectId(Long id, Long projectId);

        @Query("select a from Analysis a where a.sourceId = :sourceId")
        List<?> unusedParameter(@Param("projectId") Long projectId, @Param("sourceId") Long sourceId);

        @Query(value = "select a from Analysis a where a.projectId = :projectId", countQuery = "select count(a) from Analysis a")
        List<?> unusedInTheCount(@Param("projectId") Long projectId);
    }

    private static boolean namesTheProject(Class<?> repository, Method method) {
        boolean parameter = Arrays.stream(method.getParameters()).anyMatch(p -> p.getName().equals("projectId"));
        Query query = AnnotatedElementUtils.findMergedAnnotation(method, Query.class);
        if (query != null) {
            return parameter && query.value().contains(":projectId")
                    && (query.countQuery().isEmpty() || query.countQuery().contains(":projectId"));
        }
        // A fragment (LogEntrySearch) is written by hand; ProjectQueryIsolationIT shows that it filters.
        boolean fragment = !Repository.class.isAssignableFrom(method.getDeclaringClass());
        return parameter && (fragment || derivedQueryFilters(repository, method.getName()));
    }

    /** Read like Spring Data does: each alternative of an Or must require exactly this project. */
    private static boolean derivedQueryFilters(Class<?> repository, String name) {
        List<PartTree.OrPart> alternatives = new PartTree(name, entityOf(repository)).stream().toList();
        return !alternatives.isEmpty() && alternatives.stream().allMatch(alternative -> alternative.stream()
                .anyMatch(part -> part.getType() == Part.Type.SIMPLE_PROPERTY
                        && part.getProperty().toDotPath().equals("projectId")));
    }

    private static Stream<Method> methods(Class<?> repository) {
        return Arrays.stream(repository.getMethods()).filter(method -> !method.isBridge());
    }

    private static String signature(Class<?> repository, Method method) {
        return repository.getSimpleName() + "." + method.getName() + Arrays.stream(method.getParameterTypes())
                .map(Class::getSimpleName).collect(Collectors.joining(", ", "(", ")"));
    }

    private static Class<?> entityOf(Class<?> repository) {
        return new DefaultRepositoryMetadata(repository).getDomainType();
    }

    private static Stream<Class<?>> allProjectRepositories() {
        return projectRepositories().values().stream().flatMap(List::stream);
    }

    /** The repositories of every table that belongs to a project. */
    private static Map<String, List<Class<?>>> projectRepositories() {
        var scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition definition) {
                return definition.getMetadata().isInterface() && definition.getMetadata().isIndependent();
            }
        };
        scanner.addIncludeFilter(new AssignableTypeFilter(Repository.class));
        List<Class<?>> found = new ArrayList<>();
        for (BeanDefinition definition : scanner.findCandidateComponents("com.faultlens")) {
            Class<?> repository = load(definition.getBeanClassName());
            if (repository != Careless.class && isProjectData(entityOf(repository))) {
                found.add(repository);
            }
        }
        assertThat(found).contains(AnalysisRepository.class, AlarmRepository.class);
        return repositoriesByTable(found);
    }

    private static Map<String, List<Class<?>>> repositoriesByTable(List<Class<?>> repositories) {
        return repositories.stream().collect(Collectors.groupingBy(
                repository -> entityOf(repository).getAnnotation(Table.class).name(), TreeMap::new, Collectors.toList()));
    }

    /** Carries workspace and project, unlike the platform tables (e.g. project_members, which say who may use one). */
    private static boolean isProjectData(Class<?> entity) {
        return Arrays.stream(entity.getDeclaredFields()).map(Field::getName).toList()
                .containsAll(List.of("workspaceId", "projectId"));
    }

    private static Class<?> load(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
