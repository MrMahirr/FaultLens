import type { APIRequestContext, APIResponse } from "@playwright/test";
import { E2E_API_URL, uniqueTag } from "./env";
import { MailpitClient } from "./mailpit";

export interface AuthConfig {
  registration_enabled: boolean;
  google_enabled: boolean;
  password_reset_enabled: boolean;
  workspace_restore_days: number;
}

export interface ApiProject {
  id: number;
  slug: string;
  name: string;
  role: string;
}

export interface ApiWorkspace {
  id: number;
  slug: string;
  name: string;
  type: "COMPANY" | "PERSONAL";
  role: "OWNER" | "ADMIN" | "MEMBER";
  managed: boolean;
  allow_host_sources: boolean;
  projects: ApiProject[];
}

export interface ProvisionedUser {
  username: string;
  email: string;
  password: string;
  token: string;
  workspace: ApiWorkspace;
  project: ApiProject;
}

interface ApiEnvelope<T> {
  success: boolean;
  data: T;
  message?: string;
}

async function expectOkJson<T>(response: APIResponse, label: string): Promise<T> {
  if (!response.ok()) {
    const body = await response.text();
    throw new Error(`${label} failed with ${response.status()}: ${body}`);
  }
  const json = (await response.json()) as ApiEnvelope<T>;
  return json.data;
}

function authHeaders(token: string, projectId?: number): Record<string, string> {
  return {
    Authorization: `Bearer ${token}`,
    ...(projectId !== undefined ? { "X-FaultLens-Project": String(projectId) } : {}),
  };
}

/**
 * Direct backend API helper for E2E setup and assertions.
 * Provisions users, workspaces, sources, API keys, logs and alarm rules over HTTP so tests only
 * drive the browser for the user journeys under test.
 */
export class FaultLensApi {
  constructor(
    private readonly request: APIRequestContext,
    private readonly mailpit: MailpitClient,
    private readonly apiUrl: string = E2E_API_URL,
  ) {}

  async getAuthConfig(): Promise<AuthConfig> {
    const res = await this.request.get(`${this.apiUrl}/auth/config`);
    return expectOkJson<AuthConfig>(res, "GET /auth/config");
  }

  /**
   * Registers a new user, reads their verification link from Mailpit, verifies their email via the
   * API, and returns their credentials, access token, primary workspace, and default project.
   */
  async registerAndVerifyUser(options: {
    prefix: string;
    accountType?: "PERSONAL" | "COMPANY";
    workspaceName?: string;
    password?: string;
    locale?: "en" | "tr";
    /** For recordings, where the address is visible; defaults to the E2E domain. */
    emailDomain?: string;
  }): Promise<ProvisionedUser> {
    const tag = uniqueTag(options.prefix);
    const username = tag;
    const email = `${tag}@${options.emailDomain ?? "e2e.faultlens.test"}`;
    const password = options.password ?? "E2ePass!2026";
    const accountType = options.accountType ?? "PERSONAL";
    const workspaceName =
      options.workspaceName ?? (accountType === "COMPANY" ? `Company ${tag}` : `Workspace ${tag}`);

    const beforeRegister = Date.now();
    const regRes = await this.request.post(`${this.apiUrl}/auth/register`, {
      data: {
        username,
        email,
        password,
        account_type: accountType,
        workspace_name: workspaceName,
        locale: options.locale ?? "en",
      },
    });
    if (regRes.status() !== 202) {
      throw new Error(`POST /auth/register failed (${regRes.status()}): ${await regRes.text()}`);
    }

    const message = await this.mailpit.waitForMessage(email, {
      contains: "/verify-email#token=",
      afterMs: beforeRegister,
    });
    const link = this.mailpit.extractLink(message, "/verify-email");
    const tokenFromEmail = this.mailpit.extractHashToken(link);

    const verifyRes = await this.request.post(`${this.apiUrl}/auth/verify-email`, {
      data: { token: tokenFromEmail, password },
    });
    const verified = await expectOkJson<{ token: string }>(verifyRes, "POST /auth/verify-email");

    const workspaces = await this.listWorkspaces(verified.token);
    const workspace = workspaces[0];
    if (!workspace || !workspace.projects[0]) {
      throw new Error(`No workspace/project provisioned for ${username}`);
    }

    return {
      username,
      email,
      password,
      token: verified.token,
      workspace,
      project: workspace.projects[0],
    };
  }

  async login(username: string, password: string): Promise<APIResponse> {
    return this.request.post(`${this.apiUrl}/auth/login`, {
      data: { username, password },
    });
  }

  async listWorkspaces(token: string): Promise<ApiWorkspace[]> {
    const res = await this.request.get(`${this.apiUrl}/workspaces`, {
      headers: authHeaders(token),
    });
    return expectOkJson<ApiWorkspace[]>(res, "GET /workspaces");
  }

  async createStaff(
    ownerToken: string,
    workspaceId: number,
    input: {
      username: string;
      temporaryPassword: string;
      role: "ADMIN" | "MEMBER";
      projectRoles?: Array<{ project_id: number; role: "EDITOR" | "VIEWER" }>;
      email?: string;
    },
  ): Promise<{ user_id: number; username: string }> {
    const res = await this.request.post(`${this.apiUrl}/workspaces/${workspaceId}/staff`, {
      headers: authHeaders(ownerToken),
      data: {
        username: input.username,
        ...(input.email ? { email: input.email } : {}),
        role: input.role,
        project_roles: input.projectRoles ?? [],
        temporary_password: input.temporaryPassword,
      },
    });
    return expectOkJson<{ user_id: number; username: string }>(res, "POST /workspaces/{id}/staff");
  }

  async createInvitation(
    ownerToken: string,
    workspaceId: number,
    input: {
      email: string;
      role: "ADMIN" | "MEMBER";
      projectRoles?: Array<{ project_id: number; role: "EDITOR" | "VIEWER" }>;
      locale?: "en" | "tr";
    },
  ): Promise<{ id: number; email: string }> {
    const res = await this.request.post(`${this.apiUrl}/workspaces/${workspaceId}/invitations`, {
      headers: authHeaders(ownerToken),
      data: {
        email: input.email,
        role: input.role,
        project_roles: input.projectRoles ?? [],
        locale: input.locale ?? "en",
      },
    });
    return expectOkJson<{ id: number; email: string }>(res, "POST /workspaces/{id}/invitations");
  }

  async renameProject(token: string, projectId: number, name: string): Promise<ApiProject> {
    const res = await this.request.patch(`${this.apiUrl}/projects/${projectId}`, {
      headers: authHeaders(token),
      data: { name },
    });
    return expectOkJson<ApiProject>(res, "PATCH /projects/{id}");
  }

  async createProject(token: string, workspaceId: number, name: string): Promise<ApiProject> {
    const res = await this.request.post(`${this.apiUrl}/workspaces/${workspaceId}/projects`, {
      headers: authHeaders(token),
      data: { name },
    });
    return expectOkJson<ApiProject>(res, "POST /workspaces/{id}/projects");
  }

  async createDeployment(
    token: string,
    projectId: number,
    input: { serviceName: string; version: string; deployedAt: Date; deployedBy: string },
  ): Promise<{ id: number }> {
    const res = await this.request.post(`${this.apiUrl}/deployments`, {
      headers: authHeaders(token, projectId),
      data: {
        service_name: input.serviceName,
        version: input.version,
        environment: "PRODUCTION",
        status: "SUCCESS",
        deployed_at: input.deployedAt.toISOString(),
        deployed_by: input.deployedBy,
      },
    });
    return expectOkJson<{ id: number }>(res, "POST /deployments");
  }

  async createHttpSource(
    token: string,
    projectId: number,
    name: string,
  ): Promise<{ id: number; name: string; enabled: boolean }> {
    const res = await this.request.post(`${this.apiUrl}/sources`, {
      headers: authHeaders(token, projectId),
      data: { name, type: "HTTP", config: "{}", enabled: true },
    });
    return expectOkJson<{ id: number; name: string; enabled: boolean }>(res, "POST /sources");
  }

  async listSources(
    token: string,
    projectId: number,
  ): Promise<Array<{ id: number; name: string; enabled: boolean }>> {
    const res = await this.request.get(`${this.apiUrl}/sources`, {
      headers: authHeaders(token, projectId),
    });
    return expectOkJson<Array<{ id: number; name: string; enabled: boolean }>>(res, "GET /sources");
  }

  async createIngestApiKey(
    token: string,
    projectId: number,
    sourceId: number,
    name: string,
  ): Promise<{ token: string }> {
    const res = await this.request.post(`${this.apiUrl}/api-keys`, {
      headers: authHeaders(token, projectId),
      data: { name, scopes: ["logs:ingest"], source_id: sourceId },
    });
    return expectOkJson<{ token: string }>(res, "POST /api-keys");
  }

  async ingestLog(apiKeyToken: string, message: string, serviceName = "e2e-svc"): Promise<void> {
    await this.ingest(apiKeyToken, { message, severity: "ERROR", service_name: serviceName });
  }

  /** Posts to the ingest endpoint the way the curl example of an HTTP source does. */
  async ingest(apiKeyToken: string, body: unknown): Promise<void> {
    const res = await this.request.post(`${this.apiUrl}/ingest/logs`, {
      headers: { Authorization: `Bearer ${apiKeyToken}` },
      data: body,
    });
    if (res.status() !== 202) {
      throw new Error(`POST /ingest/logs failed (${res.status()}): ${await res.text()}`);
    }
  }

  async waitForLogGroup(
    token: string,
    projectId: number,
    messageSubstring: string,
    timeoutMs = 60_000,
  ): Promise<{ id: number; first_message: string }> {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const res = await this.request.get(`${this.apiUrl}/logs/groups?page=0&size=50`, {
        headers: authHeaders(token, projectId),
      });
      if (res.ok()) {
        const page = await expectOkJson<{
          content: Array<{ id: number; first_message: string }>;
        }>(res, "GET /logs/groups");
        const found = page.content.find((g) => g.first_message?.includes(messageSubstring));
        if (found) return found;
      }
      await new Promise((r) => setTimeout(r, 300));
    }
    throw new Error(`Timed out waiting for log group containing "${messageSubstring}"`);
  }

  async createAlarmRule(
    token: string,
    projectId: number,
    name: string,
  ): Promise<{ id: number; name: string }> {
    const res = await this.request.post(`${this.apiUrl}/alarms/rules`, {
      headers: authHeaders(token, projectId),
      data: {
        name,
        type: "NEW_GROUP",
        severity: "ERROR",
        channels: ["IN_APP"],
        enabled: true,
      },
    });
    return expectOkJson<{ id: number; name: string }>(res, "POST /alarms/rules");
  }

  /** A NEW_GROUP or other rule with any of the fields the API takes. */
  async createRule(
    token: string,
    projectId: number,
    rule: { name: string; type: string; severity: string; channels: string[]; enabled: boolean },
  ): Promise<{ id: number; name: string }> {
    const res = await this.request.post(`${this.apiUrl}/alarms/rules`, {
      headers: authHeaders(token, projectId),
      data: rule,
    });
    return expectOkJson<{ id: number; name: string }>(res, "POST /alarms/rules");
  }

  async rawGet(path: string, token: string, projectId?: number): Promise<APIResponse> {
    return this.request.get(`${this.apiUrl}${path}`, {
      headers: authHeaders(token, projectId),
    });
  }
}
