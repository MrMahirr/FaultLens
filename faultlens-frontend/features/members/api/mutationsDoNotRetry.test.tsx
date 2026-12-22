import { QueryClientProvider } from "@tanstack/react-query";
import { act, renderHook, waitFor } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { API, fail, server } from "@/test/msw/server";
import { createQueryClient } from "@/shared/lib/queryClient";
import { signInAccount } from "../testing/fixtures";
import { useLeaveWorkspace } from "../hooks/useLeaveWorkspace";
import { workspace } from "../testing/fixtures";
import { useAcceptInvitation, useRegisterInvited } from "./useInvitationLink";
import {
  useConvertToCompanyMutation,
  useCreateInvitationMutation,
  useCreateStaffMutation,
  useRemoveMemberMutation,
  useResendInvitationMutation,
  useResetMemberPasswordMutation,
  useRevokeInvitationMutation,
  useTransferOwnershipMutation,
  useUpdateMemberMutation,
} from "./useMembers";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn() }),
}));

/**
 * The app's real client does not retry failed mutations by default (`mutations.retry: 0` in
 * `shared/lib/queryClient.ts`), and each of these hooks also pins `retry: false` as defence in
 * depth. None of these calls may repeat: a lost answer to "create staff" would come back as
 * USERNAME_TAKEN for an account that exists, a second "resend" mails again, and a second "transfer"
 * is refused because the first worked. The tests use the production factory so any regression in
 * client defaults or hook options is caught here.
 */
function wrapperFor() {
  const client = createQueryClient();
  return function Wrapper({ children }: { children: ReactNode }) {
    return <QueryClientProvider client={client}>{children}</QueryClientProvider>;
  };
}

interface Case {
  name: string;
  method: "post" | "patch" | "delete";
  path: string;
  run: () => { mutateAsync: (variables: never) => Promise<unknown> };
  variables: unknown;
}

const useAcceptWithToken = () => useAcceptInvitation("token");
const useRegisterWithToken = () => useRegisterInvited("token");

const CASES: Case[] = [
  {
    name: "create staff",
    method: "post",
    path: "/workspaces/10/staff",
    run: useCreateStaffMutation,
    variables: {
      workspaceId: 10,
      input: { username: "a.b", role: "MEMBER", projectRoles: [], temporaryPassword: "x" },
    },
  },
  {
    name: "update member",
    method: "patch",
    path: "/workspaces/10/members/2",
    run: useUpdateMemberMutation,
    variables: { workspaceId: 10, userId: 2, input: { role: "ADMIN" } },
  },
  {
    name: "remove member",
    method: "delete",
    path: "/workspaces/10/members/2",
    run: useRemoveMemberMutation,
    variables: { workspaceId: 10, userId: 2 },
  },
  {
    name: "reset password",
    method: "post",
    path: "/workspaces/10/members/2/reset-password",
    run: useResetMemberPasswordMutation,
    variables: { workspaceId: 10, userId: 2, input: { temporaryPassword: "x" } },
  },
  {
    name: "transfer ownership",
    method: "post",
    path: "/workspaces/10/transfer-ownership",
    run: useTransferOwnershipMutation,
    variables: { workspaceId: 10, userId: 2 },
  },
  {
    name: "convert to company",
    method: "post",
    path: "/workspaces/10/convert-to-company",
    run: useConvertToCompanyMutation,
    variables: { workspaceId: 10 },
  },
  {
    name: "create invitation",
    method: "post",
    path: "/workspaces/10/invitations",
    run: useCreateInvitationMutation,
    variables: { workspaceId: 10, input: { email: "a@b.co", role: "MEMBER", projectRoles: [] } },
  },
  {
    name: "resend invitation",
    method: "post",
    path: "/workspaces/10/invitations/5/resend",
    run: useResendInvitationMutation,
    variables: { workspaceId: 10, invitationId: 5 },
  },
  {
    name: "revoke invitation",
    method: "delete",
    path: "/workspaces/10/invitations/5",
    run: useRevokeInvitationMutation,
    variables: { workspaceId: 10, invitationId: 5 },
  },
  {
    name: "accept invitation",
    method: "post",
    path: "/invitations/accept",
    run: useAcceptWithToken,
    variables: undefined,
  },
  {
    name: "register invited",
    method: "post",
    path: "/invitations/register",
    run: useRegisterWithToken,
    variables: { username: "new.one", password: "Str0ng!Passw0rd" },
  },
  {
    name: "leave workspace",
    method: "delete",
    path: "/workspaces/10/members/1",
    run: useLeaveWorkspace,
    variables: workspace(),
  },
];

describe("member and invitation writes are never repeated by the client", () => {
  beforeEach(() => signInAccount(1, "alice"));

  it.each(CASES)("$name is sent once when it fails", async ({ method, path, run, variables }) => {
    let calls = 0;
    server.use(
      http[method](`${API}${path}`, () => {
        calls += 1;
        return HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 });
      }),
    );
    const { result } = renderHook(() => run(), { wrapper: wrapperFor() });

    await act(async () => {
      await result.current.mutateAsync(variables as never).catch(() => undefined);
    });

    await waitFor(() => expect(calls).toBeGreaterThan(0));
    // The retry would wait one second; give it a chance to show itself.
    await new Promise((resolve) => setTimeout(resolve, 1300));
    expect(calls).toBe(1);
  });
});
