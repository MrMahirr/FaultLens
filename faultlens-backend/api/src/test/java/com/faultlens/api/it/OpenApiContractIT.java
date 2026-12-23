package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.core.util.DefaultIndenter;
import tools.jackson.core.util.DefaultPrettyPrinter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.json.JsonMapper;

/**
 * The API contract (P10 / 1.3): {@code /v3/api-docs} must equal the committed
 * {@code contracts/openapi.json}, from which the frontend generates its TypeScript types
 * ({@code pnpm gen:api}). A controller or DTO change that alters the API fails here until the
 * contract is regenerated, so the frontend can never silently drift from the backend.
 *
 * <p>Regenerate after an intended change:
 * <pre>./mvnw verify -DskipUTs -pl api -am -Dit.test=OpenApiContractIT -Dcontracts.update=true</pre>
 * then {@code pnpm gen:api} in faultlens-frontend, and commit both files.
 *
 * <p>The document is also checked against the real JSON of the main endpoints (the field sets
 * pinned by {@link ApiContractIT}): the schemas must use the wire names, not the Java ones.
 */
class OpenApiContractIT extends AbstractIntegrationTest {
    /** The IT runs in faultlens-backend/api; the contract lives at the repository root. */
    private static final Path CONTRACT = Path.of("..", "..", "contracts", "openapi.json");
    private static final Path GENERATED = Path.of("target", "openapi.json");

    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    /**
     * Jackson's default pretty printer, but with an LF line feed instead of the system line
     * separator: on Windows INDENT_OUTPUT writes CRLF, so the contract regenerated there differed
     * byte for byte from one generated on Linux (and mixed CRLF with the final LF). Arrays stay
     * on one line, as with the default printer.
     */
    private static final ObjectWriter PRETTY = MAPPER.writer()
            .with(new DefaultPrettyPrinter().withObjectIndenter(new DefaultIndenter("  ", "\n")));

    /** OpenAPI component schema → the JSON field set ApiContractIT pins for it. */
    private static final Map<String, Set<String>> WIRE_FIELDS = Map.ofEntries(
            Map.entry("AlarmDto", ApiContractIT.ALARM),
            Map.entry("AlarmStatsDto", ApiContractIT.ALARM_STATS),
            Map.entry("LogEntryDto", ApiContractIT.LOG_ENTRY),
            Map.entry("LogGroupDto", ApiContractIT.LOG_GROUP),
            Map.entry("LogGroupEventDto", ApiContractIT.LOG_GROUP_EVENT),
            Map.entry("LogGroupCommentDto", ApiContractIT.LOG_GROUP_COMMENT),
            Map.entry("LogContextDto", ApiContractIT.LOG_CONTEXT),
            Map.entry("AnalysisResultDto", ApiContractIT.ANALYSIS),
            Map.entry("DeploymentDto", ApiContractIT.DEPLOYMENT),
            Map.entry("LogSourceDto", ApiContractIT.SOURCE),
            Map.entry("NotificationSettingsResponse", ApiContractIT.NOTIFICATION_SETTINGS),
            Map.entry("SystemSettingsResponse", ApiContractIT.SYSTEM_SETTINGS),
            Map.entry("DefaultLanguageResponse", ApiContractIT.DEFAULT_LANGUAGE),
            Map.entry("ProfileResponse", ApiContractIT.PROFILE),
            Map.entry("TokenResponse", ApiContractIT.TOKEN),
            Map.entry("ProfileUpdateResponse", ApiContractIT.PROFILE_UPDATE),
            Map.entry("AuthConfigResponse", ApiContractIT.AUTH_CONFIG),
            Map.entry("RegistrationAcceptedResponse", ApiContractIT.REGISTRATION_ACCEPTED),
            Map.entry("EmailConfirmationAcceptedResponse", ApiContractIT.EMAIL_CONFIRMATION_ACCEPTED),
            Map.entry("ConfirmEmailResponse", ApiContractIT.CONFIRM_EMAIL),
            Map.entry("ConfirmEmailChangeResponse", ApiContractIT.CONFIRM_EMAIL_CHANGE),
            Map.entry("ForgotPasswordAcceptedResponse", ApiContractIT.FORGOT_PASSWORD_ACCEPTED),
            Map.entry("PasswordSetupAcceptedResponse", ApiContractIT.PASSWORD_SETUP_ACCEPTED),
            Map.entry("ResetPasswordResponse", ApiContractIT.RESET_PASSWORD),
            Map.entry("DeleteAccountResponse", ApiContractIT.DELETE_ACCOUNT_RESPONSE),
            Map.entry("AccountIdentitiesResponse", ApiContractIT.ACCOUNT_IDENTITIES),
            Map.entry("LinkedIdentityDto", ApiContractIT.LINKED_IDENTITY),
            Map.entry("LinkGoogleResponse", ApiContractIT.LINK_GOOGLE),
            Map.entry("ErrorEnvelope", ApiContractIT.ERROR_ENVELOPE),
            // Same as the wire, plus the suggestion that only a SLUG_TAKEN answer carries, the details of
            // SOLE_OWNER / OWNERSHIP_TRANSFER_REQUIRED and the workspaces of OWNERSHIP_TRANSFER_REQUIRED.
            Map.entry("ErrorBody", Set.of("code", "message", "timestamp", "suggestion", "details", "workspaces")),
            Map.entry("WorkspaceRef", Set.of("slug", "name")),
            Map.entry("EmailChangePreviewResponse", Set.of("username", "new_email_masked")),
            Map.entry("CancelEmailChangeResponse", Set.of("status")),
            // P11 / 18, 23: WorkspaceMemberIT reads these on the wire.
            Map.entry("WorkspaceMemberResponse", Set.of("user_id", "username", "email", "pending_email", "role",
                    "managed", "must_change_password", "joined_at", "project_roles")),
            Map.entry("ProjectRoleAssignment", Set.of("project_id", "role")),
            Map.entry("CreateStaffRequest", Set.of("username", "email", "role", "project_roles", "temporary_password")),
            Map.entry("UpdateMemberRequest", Set.of("role", "project_roles")),
            Map.entry("ResetMemberPasswordRequest", Set.of("temporary_password")),
            Map.entry("TransferOwnershipRequest", Set.of("user_id")),
            // P11 / 19: InvitationIT reads these on the wire; no answer has a token.
            Map.entry("CreateInvitationRequest", Set.of("email", "role", "project_roles", "locale")),
            Map.entry("InvitationResponse", Set.of("id", "email", "role", "project_roles", "locale", "status",
                    "invited_by", "created_at", "expires_at")),
            Map.entry("InvitationTokenRequest", Set.of("token")),
            Map.entry("InvitationPreviewResponse", Set.of("workspace_name", "workspace_type", "inviter_username",
                    "email_masked", "role", "expires_at", "account_exists")),
            Map.entry("RegisterInvitedRequest", Set.of("token", "username", "password", "locale")),
            // P11 / 22: WorkspaceUsageIT reads these on the wire.
            Map.entry("WorkspaceUsageResponse", Set.of("unlimited", "resets_at", "daily_lines", "projects",
                    "members", "sources")),
            Map.entry("Usage", Set.of("used", "limit")),
            // P11 / 23: WorkspaceDeletionIT reads this on the wire.
            Map.entry("DeletedWorkspaceResponse", Set.of("id", "slug", "name", "type", "deleted_at", "purge_after")));

    @Test
    void schemasUseTheWireFieldNames() throws IOException {
        JsonNode schemas = document().at("/components/schemas");
        WIRE_FIELDS.forEach((schema, fields) -> assertThat(schemas.at("/" + schema + "/properties").propertyNames())
                .as("properties of schema %s", schema)
                .containsExactlyInAnyOrderElementsOf(fields));
        assertThat(schemas.at("/PagedResponseLogEntryDto/properties").propertyNames())
                .as("page envelope")
                .containsExactlyInAnyOrderElementsOf(ApiContractIT.PAGE);
    }

    /**
     * Responses that are untyped on purpose. OTLP/HTTP answers an ExportLogsServiceResponse; with
     * no partial_success it is the empty object the protocol defines, not data for the UI.
     */
    private static final Set<String> UNTYPED_ALLOWED = Set.of("ingestOtlpLogs application/json");

    @Test
    void everyEndpointHasATypedResponse() throws IOException {
        JsonNode document = document();
        List<String> untyped = new ArrayList<>();
        document.at("/paths").forEach(path -> path.forEach(operation -> {
            String operationId = operation.at("/operationId").asText();
            operation.at("/responses").forEach(response -> response.at("/content").propertyNames().forEach(media -> {
                if (!UNTYPED_ALLOWED.contains(operationId + " " + media)) {
                    collectUntyped(document, response.at("/content/" + escape(media) + "/schema"),
                            operationId + " " + media, new java.util.HashSet<>(), untyped);
                }
            }));
        }));
        // An untyped object is `unknown` (or `Record<string, never>`) in the generated TypeScript:
        // ApiResponse<?>, Object, Map<String, Object> (e.g. ApiResponseObject).
        assertThat(untyped).as("untyped response schemas").isEmpty();
    }

    /** Walks a schema (following $refs once each) and records objects with no declared shape. */
    private static void collectUntyped(JsonNode document, JsonNode schema, String where, Set<String> seen,
                                       List<String> untyped) {
        if (schema.isMissingNode() || schema.isNull()) {
            return;
        }
        if (schema.has("$ref")) {
            String ref = schema.at("/$ref").asText();
            if (seen.add(ref)) {
                collectUntyped(document, document.at(ref.substring(1)), where + " > " + ref.substring(ref.lastIndexOf('/') + 1),
                        seen, untyped);
            }
            return;
        }
        schema.at("/properties").forEach(property -> collectUntyped(document, property, where, seen, untyped));
        collectUntyped(document, schema.at("/items"), where + "[]", seen, untyped);
        JsonNode additional = schema.at("/additionalProperties");
        if (additional.isObject() && !additional.isEmpty()) {
            collectUntyped(document, additional, where + "{}", seen, untyped);
        }

        boolean object = schema.at("/type").asText("object").equals("object") && !schema.has("items")
                && !schema.has("oneOf") && !schema.has("anyOf") && !schema.has("allOf") && !schema.has("enum");
        boolean shapeless = !schema.has("properties")
                && (additional.isMissingNode() || additional.isBoolean() || additional.isEmpty());
        if (object && shapeless && !schema.has("format")) {
            untyped.add(where);
        }
    }

    /** JSON Pointer escaping for a media type such as "application/json". */
    private static String escape(String token) {
        return token.replace("~", "~0").replace("/", "~1");
    }

    /**
     * Success status per operation, where it is not 200. The handlers set it on their
     * ResponseEntity; @ResponseStatus on the handler is what makes the document say so (the real
     * status is pinned by the endpoint ITs).
     */
    private static final Map<String, List<String>> SUCCESS_STATUS = Map.ofEntries(
            Map.entry("alarmRuleCreate", List.of("201")),
            Map.entry("apiKeyCreate", List.of("201")),
            Map.entry("sourceCreate", List.of("201")),
            Map.entry("platformUserCreate", List.of("201")),
            Map.entry("workspaceCreate", List.of("201")),
            Map.entry("workspaceCreateProject", List.of("201")),
            Map.entry("logAddGroupComment", List.of("201")),
            Map.entry("ingestJson", List.of("202")),
            Map.entry("accountRegister", List.of("202")),
            Map.entry("accountResendVerification", List.of("202")),
            Map.entry("accountRequestEmailVerification", List.of("202")),
            Map.entry("accountForgotPassword", List.of("202")),
            Map.entry("accountRequestPasswordSetup", List.of("202")),
            Map.entry("accountDelete", List.of("202", "204")),
            Map.entry("alarmDelete", List.of("204")),
            Map.entry("alarmRuleDelete", List.of("204")),
            Map.entry("apiKeyRevoke", List.of("204")),
            Map.entry("authLogout", List.of("204")),
            Map.entry("authRevokeAllSessions", List.of("204")),
            Map.entry("accountCancelPendingEmail", List.of("204")),
            Map.entry("accountConfirmDelete", List.of("204")),
            Map.entry("accountIdentityUnlinkGoogle", List.of("204")),
            Map.entry("logDeleteGroupComment", List.of("204")),
            Map.entry("sourceDelete", List.of("204")),
            Map.entry("platformUserDelete", List.of("204")),
            Map.entry("projectDelete", List.of("204")),
            Map.entry("workspaceDelete", List.of("204")),
            Map.entry("workspaceMemberCreateStaff", List.of("201")),
            Map.entry("workspaceMemberRemove", List.of("204")),
            Map.entry("workspaceMemberResetPassword", List.of("204")),
            Map.entry("workspaceMemberTransferOwnership", List.of("204")),
            Map.entry("workspaceInvitationCreate", List.of("201")),
            Map.entry("workspaceInvitationRevoke", List.of("204")));

    @Test
    void documentsTheRealSuccessStatus() throws IOException {
        Map<String, List<String>> successCodes = new java.util.HashMap<>();
        document().at("/paths").forEach(path -> path.forEach(operation -> {
            List<String> codes = new ArrayList<>();
            operation.at("/responses").propertyNames().forEach(code -> {
                if (code.startsWith("2")) {
                    codes.add(code);
                }
            });
            successCodes.put(operation.at("/operationId").asText(), codes);
        }));
        successCodes.forEach((operationId, codes) -> assertThat(codes)
                .as("success responses of %s", operationId)
                .containsExactlyInAnyOrderElementsOf(SUCCESS_STATUS.getOrDefault(operationId, List.of("200"))));
    }

    @Test
    void documentsWhichCredentialEachOperationTakes() throws IOException {
        JsonNode paths = document().at("/paths");
        // Ingest: API key only (user tokens get 403).
        assertThat(paths.at("/~1api~1v1~1ingest~1logs/post/security").toString())
                .isEqualTo("[{\"apiKey\":[\"logs:ingest\"]}]");
        assertThat(paths.at("/~1v1~1logs/post/security").toString())
                .isEqualTo("[{\"apiKey\":[\"logs:ingest\"]}]");
        // Scoped endpoints: a user token or a key with the scope.
        assertThat(paths.at("/~1api~1v1~1deployments/post/security").toString())
                .isEqualTo("[{\"bearerAuth\":[]},{\"apiKey\":[\"deployments:write\"]}]");
        assertThat(paths.at("/~1api~1v1~1alarms/get/security").toString())
                .isEqualTo("[{\"bearerAuth\":[]},{\"apiKey\":[\"alarms:read\"]}]");
        // Others: the document-wide user token.
        assertThat(paths.at("/~1api~1v1~1sources/get/security").isMissingNode()).isTrue();
    }

    /** Written out here rather than taken from the production list, like the paths in the base class. */
    private static final List<String> WITHOUT_PROJECT = List.of(
            "/api/v1/auth/", "/api/v1/account/", "/api/v1/platform", "/api/v1/settings", "/api/v1/workspaces", "/api/v1/projects",
            "/api/v1/invitations/", "/api/v1/ingest/", "/v1/logs");

    @Test
    void documentsTheProjectHeaderWhereItIsNeededAndOnlyThere() throws IOException {
        JsonNode document = document();
        JsonNode parameters = document.at("/components/parameters");
        assertThat(parameters.at("/Project/name").asText()).isEqualTo("X-FaultLens-Project");
        assertThat(parameters.at("/Project/required").asBoolean()).isTrue();
        // A key brings its own project, so here the schema cannot demand the header.
        assertThat(parameters.at("/ProjectForUsers/name").asText()).isEqualTo("X-FaultLens-Project");
        assertThat(parameters.at("/ProjectForUsers/required").asBoolean(false)).isFalse();

        document.at("/paths").propertyStream().forEach(path -> path.getValue().forEach(operation -> {
            List<String> refs = operation.at("/parameters").valueStream()
                    .map(parameter -> parameter.at("/$ref").asText(""))
                    .filter(ref -> ref.startsWith("#/components/parameters/Project")).toList();
            boolean acceptsKeys = operation.at("/security").toString().contains("apiKey");
            if (WITHOUT_PROJECT.stream().anyMatch(path.getKey()::startsWith)) {
                assertThat(refs).as(path.getKey()).isEmpty();
            } else {
                assertThat(refs).as(path.getKey()).containsExactly(
                        "#/components/parameters/" + (acceptsKeys ? "ProjectForUsers" : "Project"));
            }
        }));
    }

    @Test
    void documentsTheIngestBodies() throws IOException {
        JsonNode paths = document().at("/paths");
        assertThat(paths.at("/~1api~1v1~1ingest~1logs/post/requestBody/content/application~1json/schema/oneOf").size())
                .as("single record, array, {logs: [...]}")
                .isEqualTo(3);
        assertThat(paths.at("/~1v1~1logs/post/requestBody/content").propertyNames())
                .containsExactlyInAnyOrder("application/json", "application/x-protobuf");
    }

    @Test
    void everyOperationDocumentsTheErrorEnvelope() throws IOException {
        List<String> missing = new ArrayList<>();
        document().at("/paths").forEach(path -> path.forEach(operation -> {
            if (!operation.at("/responses/default/content/application~1json/schema/$ref").asText()
                    .equals("#/components/schemas/ErrorEnvelope")) {
                missing.add(operation.at("/operationId").asText());
            }
        }));
        assertThat(missing).as("operations without the error envelope").isEmpty();
    }

    @Test
    void operationIdsAreStableAndUnique() throws IOException {
        List<String> ids = new ArrayList<>();
        document().at("/paths").forEach(path -> path.forEach(operation -> {
            if (operation.has("operationId")) {
                ids.add(operation.at("/operationId").asText());
            }
        }));
        assertThat(ids).as("operation ids").isNotEmpty().doesNotHaveDuplicates();
        // A numeric suffix (list_7) means springdoc deduplicated a clash: positional, so unstable.
        assertThat(ids).as("operation ids with a positional suffix").noneMatch(id -> id.matches(".*_[0-9]+"));
    }

    @Test
    void matchesTheCommittedContract() throws IOException {
        JsonNode actual = document();
        String rendered = PRETTY.writeValueAsString(actual) + "\n";
        Files.createDirectories(GENERATED.getParent());
        Files.writeString(GENERATED, rendered, StandardCharsets.UTF_8);

        if (Boolean.getBoolean("contracts.update")) {
            Files.createDirectories(CONTRACT.getParent());
            Files.writeString(CONTRACT, rendered, StandardCharsets.UTF_8);
            return;
        }

        assertThat(CONTRACT)
                .as("contracts/openapi.json is missing; run this IT with -Dcontracts.update=true")
                .exists();
        JsonNode committed = MAPPER.readTree(Files.readString(CONTRACT, StandardCharsets.UTF_8));
        assertThat(actual)
                .as("""
                        The API changed but contracts/openapi.json did not. Compare it with
                        api/target/openapi.json; if the change is intended, rerun with
                        -Dcontracts.update=true, run `pnpm gen:api` in faultlens-frontend and commit
                        both files.""")
                .isEqualTo(committed);
    }

    private JsonNode document() {
        ResponseEntity<JsonNode> response = rest.getForEntity("/v3/api-docs", JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }
}
