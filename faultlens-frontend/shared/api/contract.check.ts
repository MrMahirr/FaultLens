/**
 * Compile-time contract checks (P10 / 1.3). Nothing here runs; `pnpm typecheck` fails when a
 * hand-written DTO and the generated contract (./schema.d.ts, from contracts/openapi.json)
 * disagree:
 *  - field names: a field renamed, added or dropped on either side;
 *  - enum values: the backend added, renamed or dropped a value of an enum the UI switches on.
 *
 * The DTOs stay hand-written because they carry what the contract cannot: TS enums the UI is
 * built on, and which fields may be null (the OpenAPI document has no nullability).
 *
 * On a failure the error names the mismatching keys, e.g.
 *   Type '{ onlyInFrontend: "errorCount"; onlyInApi: "notes"; }' does not satisfy 'true'.
 * Fix the DTO (or the backend), then rerun `pnpm gen:api` if the contract changed.
 */
import type { ApiField, ApiSchema, SchemaName } from "./contract";
import type { ApiError, ApiResponse, PagedResponse } from "@/shared/types/api.types";
import type {
  AnalysisType,
  ConnectionStatus,
  LogSourceType,
  Severity,
} from "@/shared/types/common.types";
import type {
  GroupStatus,
  GroupStatusUpdate,
  LogDetailDto,
  LogEntryDto,
  LogGroupDto,
  LogGroupEventDto,
  LogGroupEventType,
  LogGroupCommentDto,
  AssignableUser,
  LogContextDto,
} from "@/features/logs/types/log.types";
import type {
  Alarm,
  AlarmChannel,
  AlarmRule,
  AlarmRuleInput,
  AlarmRuleType,
  AlarmStats,
  AlarmStatus,
} from "@/features/alarms/types/alarm.types";
import type {
  CreateInvitationInput,
  CreateStaffInput,
  Invitation,
  InvitationPreview,
  InvitationStatus,
  InvitationTokenInput,
  ProjectRoleAssignment,
  RegisterInvitedInput,
  ResetMemberPasswordInput,
  TransferOwnershipInput,
  UpdateMemberInput,
  WorkspaceMember,
} from "@/features/members/types/member.types";
import type { AnalysisResultDto } from "@/features/analyses/types/analysis.types";
import type {
  ApiKey,
  CreateApiKeyInput,
  CreatedApiKey,
} from "@/features/apiKeys/types/apiKey.types";
import type { DeploymentDto } from "@/features/deployments/types/deployment.types";
import type { ConnectionTestResponse, LogSourceDto } from "@/features/sources/types/source.types";
import type { CreateUserInput, ManagedUser } from "@/features/users/types/user.types";
import type { Role } from "@/features/auth/hooks/useCan";
import type {
  AuthConfigResponse,
  CancelEmailChangeResponse,
  ChangePasswordRequest,
  EmailChangePreviewResponse,
  ForgotPasswordAcceptedResponse,
  ForgotPasswordRequest,
  LoginRequest,
  LoginResponse,
  RegisterRequest,
  RegistrationAcceptedResponse,
  ResendVerificationRequest,
  ResetPasswordRequest,
  ResetPasswordResponse,
  VerifyEmailRequest,
} from "@/features/auth/api/authApi";
import type { DefaultLanguageDto } from "@/features/settings/api/useDefaultLanguage";
import type {
  NotificationSettingsResponseDto,
  NotificationState,
} from "@/features/settings/hooks/useNotificationSettings";
import type { SystemSettingsDto } from "@/features/platform/api/usePlatformSettings";
import type {
  CreateProjectInput,
  CreateWorkspaceInput,
  DeletedWorkspace,
  UpdateProjectInput,
  UpdateWorkspaceInput,
  Workspace,
  WorkspaceProject,
  WorkspaceRole,
  WorkspaceType,
  WorkspaceUsage,
  UsageMeter,
} from "@/features/workspaces/types/workspace.types";

/* ── Helpers ───────────────────────────────────────────────── */

type Expect<T extends true> = T;

/** `true`, or the keys that differ (shown in the compiler error). */
type SameKeys<Frontend, N extends SchemaName> = [
  Exclude<keyof Frontend, keyof ApiSchema<N>>,
  Exclude<keyof ApiSchema<N>, keyof Frontend>,
] extends [never, never]
  ? true
  : {
      onlyInFrontend: Exclude<keyof Frontend, keyof ApiSchema<N>>;
      onlyInApi: Exclude<keyof ApiSchema<N>, keyof Frontend>;
    };

/** `true`, or the values that differ. `${E}` turns a string enum into its value union. */
type SameValues<Frontend extends string, Api> = [
  Exclude<Frontend, Api>,
  Exclude<Api, Frontend>,
] extends [never, never]
  ? true
  : { onlyInFrontend: Exclude<Frontend, Api>; onlyInApi: Exclude<Api, Frontend> };

type Item<T> = T extends readonly (infer I)[] ? I : never;

/* ── Field names ───────────────────────────────────────────── */

export type FieldChecks = [
  // Envelope and paging
  Expect<SameKeys<ApiResponse<unknown>, "ApiResponseString">>,
  Expect<SameKeys<PagedResponse<unknown>, "PagedResponseLogEntryDto">>,
  // Error envelope (every operation's `default` response): getApiErrorCode reads error.code.
  Expect<SameKeys<ApiError, "ErrorEnvelope">>,
  Expect<SameKeys<ApiError["error"], "ErrorBody">>,
  Expect<SameKeys<NonNullable<ApiError["error"]["workspaces"]>[number], "WorkspaceRef">>,
  // Logs
  Expect<SameKeys<LogEntryDto, "LogEntryDto">>,
  Expect<SameKeys<LogGroupDto, "LogGroupDto">>,
  Expect<SameKeys<LogGroupEventDto, "LogGroupEventDto">>,
  Expect<SameKeys<GroupStatusUpdate, "GroupStatusUpdateRequest">>,
  Expect<SameKeys<LogGroupCommentDto, "LogGroupCommentDto">>,
  Expect<SameKeys<AssignableUser, "AssignableUser">>,
  Expect<SameKeys<LogContextDto, "LogContextDto">>,
  Expect<SameKeys<LogDetailDto, "LogDetailDto">>,
  // Alarms
  Expect<SameKeys<Alarm, "AlarmDto">>,
  Expect<SameKeys<AlarmStats, "AlarmStatsDto">>,
  Expect<SameKeys<AlarmRule, "AlarmRuleResponse">>,
  Expect<SameKeys<AlarmRuleInput, "AlarmRuleRequest">>,
  // Analyses, deployments, sources
  Expect<SameKeys<AnalysisResultDto, "AnalysisResultDto">>,
  Expect<SameKeys<DeploymentDto, "DeploymentDto">>,
  Expect<SameKeys<LogSourceDto, "LogSourceDto">>,
  Expect<SameKeys<ConnectionTestResponse, "ConnectionTestResponse">>,
  // API keys
  Expect<SameKeys<ApiKey, "ApiKeyResponse">>,
  Expect<SameKeys<CreateApiKeyInput, "CreateApiKeyRequest">>,
  Expect<SameKeys<CreatedApiKey, "CreatedApiKeyResponse">>,
  // Users, auth, settings, workspaces
  Expect<SameKeys<ManagedUser, "UserResponse">>,
  Expect<SameKeys<CreateUserInput, "CreateUserRequest">>,
  Expect<SameKeys<LoginRequest, "LoginRequest">>,
  Expect<SameKeys<LoginResponse, "TokenResponse">>,
  Expect<SameKeys<ChangePasswordRequest, "ChangePasswordRequest">>,
  Expect<SameKeys<AuthConfigResponse, "AuthConfigResponse">>,
  Expect<SameKeys<RegisterRequest, "RegisterRequest">>,
  Expect<SameKeys<RegistrationAcceptedResponse, "RegistrationAcceptedResponse">>,
  Expect<SameKeys<VerifyEmailRequest, "VerifyEmailRequest">>,
  Expect<SameKeys<ResendVerificationRequest, "ResendVerificationRequest">>,
  Expect<SameKeys<ForgotPasswordRequest, "ForgotPasswordRequest">>,
  Expect<SameKeys<ForgotPasswordAcceptedResponse, "ForgotPasswordAcceptedResponse">>,
  Expect<SameKeys<ResetPasswordRequest, "ConfirmPasswordResetRequest">>,
  Expect<SameKeys<ResetPasswordResponse, "ResetPasswordResponse">>,
  Expect<SameKeys<EmailChangePreviewResponse, "EmailChangePreviewResponse">>,
  Expect<SameKeys<CancelEmailChangeResponse, "CancelEmailChangeResponse">>,
  Expect<SameKeys<SystemSettingsDto, "SystemSettingsResponse">>,
  Expect<SameKeys<Workspace, "WorkspaceResponse">>,
  Expect<SameKeys<DeletedWorkspace, "DeletedWorkspaceResponse">>,
  Expect<SameKeys<WorkspaceProject, "WorkspaceProjectResponse">>,
  Expect<SameKeys<WorkspaceUsage, "WorkspaceUsageResponse">>,
  Expect<SameKeys<UsageMeter, "Usage">>,
  Expect<SameKeys<CreateWorkspaceInput, "CreateWorkspaceRequest">>,
  Expect<SameKeys<UpdateWorkspaceInput, "UpdateWorkspaceRequest">>,
  Expect<SameKeys<CreateProjectInput, "CreateProjectRequest">>,
  Expect<SameKeys<UpdateProjectInput, "UpdateProjectRequest">>,
  Expect<SameKeys<DefaultLanguageDto, "DefaultLanguageResponse">>,
  Expect<SameKeys<NotificationSettingsResponseDto, "NotificationSettingsResponse">>,
  Expect<SameKeys<NotificationState, "UpdateNotificationRequest">>,
  Expect<SameKeys<WorkspaceMember, "WorkspaceMemberResponse">>,
  Expect<SameKeys<ProjectRoleAssignment, "ProjectRoleAssignment">>,
  Expect<SameKeys<CreateStaffInput, "CreateStaffRequest">>,
  Expect<SameKeys<UpdateMemberInput, "UpdateMemberRequest">>,
  Expect<SameKeys<ResetMemberPasswordInput, "ResetMemberPasswordRequest">>,
  Expect<SameKeys<TransferOwnershipInput, "TransferOwnershipRequest">>,
  Expect<SameKeys<Invitation, "InvitationResponse">>,
  Expect<SameKeys<CreateInvitationInput, "CreateInvitationRequest">>,
  Expect<SameKeys<InvitationTokenInput, "InvitationTokenRequest">>,
  Expect<SameKeys<InvitationPreview, "InvitationPreviewResponse">>,
  Expect<SameKeys<RegisterInvitedInput, "RegisterInvitedRequest">>,
];

/* ── Enum values ───────────────────────────────────────────── */

export type EnumChecks = [
  Expect<SameValues<`${Severity}`, ApiField<"LogEntryDto", "severity">>>,
  Expect<SameValues<`${LogSourceType}`, ApiField<"LogSourceDto", "type">>>,
  Expect<SameValues<`${ConnectionStatus}`, ApiField<"LogSourceDto", "status">>>,
  Expect<SameValues<`${AlarmStatus}`, ApiField<"AlarmDto", "status">>>,
  Expect<SameValues<`${GroupStatus}`, ApiField<"LogGroupDto", "status">>>,
  Expect<SameValues<`${LogGroupEventType}`, ApiField<"LogGroupEventDto", "type">>>,
  Expect<SameValues<`${AlarmRuleType}`, ApiField<"AlarmRuleResponse", "type">>>,
  Expect<SameValues<`${AlarmChannel}`, Item<ApiField<"AlarmRuleResponse", "channels">>>>,
  Expect<SameValues<WorkspaceType, ApiField<"WorkspaceResponse", "type">>>,
  Expect<SameValues<WorkspaceType, ApiField<"DeletedWorkspaceResponse", "type">>>,
  Expect<SameValues<WorkspaceRole, ApiField<"WorkspaceResponse", "role">>>,
  Expect<SameValues<WorkspaceRole, ApiField<"WorkspaceMemberResponse", "role">>>,
  Expect<SameValues<WorkspaceRole, ApiField<"InvitationResponse", "role">>>,
  Expect<SameValues<InvitationStatus, ApiField<"InvitationResponse", "status">>>,
  Expect<SameValues<WorkspaceType, ApiField<"InvitationPreviewResponse", "workspaceType">>>,
];

/**
 * Not checkable here: the backend declares these as plain strings, so the contract has no
 * value list. Role ("ADMIN" | "EDITOR" | "VIEWER"), AnalysisType (engine_type), ApiKeyScope,
 * DeploymentStatus and DeploymentEnvironment are validated by the backend and pinned by its
 * tests instead.
 */
export type UncheckedEnums = [Role, AnalysisType];
