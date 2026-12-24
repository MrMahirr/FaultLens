import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor } from "@/test/rtl";
import { API, fail, ok, server } from "@/test/msw/server";
import { act, renderHook } from "@testing-library/react";
import { createTestQueryClient, queryWrapper, renderWithQuery } from "@/test/utils";
import { invitationWire, signInAccount } from "../testing/fixtures";
import {
  memberKeys,
  useConvertToCompanyMutation,
  useCreateInvitationMutation,
  useCreateStaffMutation,
  useInvitationsQuery,
  useRemoveMemberMutation,
  useResendInvitationMutation,
  useResetMemberPasswordMutation,
  useRevokeInvitationMutation,
  useTransferOwnershipMutation,
  useUpdateMemberMutation,
} from "./useMembers";

function Probe() {
  const invitations = useInvitationsQuery(10);
  const remove = useRemoveMemberMutation();
  const update = useUpdateMemberMutation();
  return (
    <>
      <p>{invitations.data?.map((entry) => entry.status).join(",") ?? "loading"}</p>
      <button onClick={() => remove.mutate({ workspaceId: 10, userId: 2 })}>remove</button>
      <button
        onClick={() =>
          update.mutate({ workspaceId: 10, userId: 2, input: { role: "MEMBER", projectRoles: [] } })
        }
      >
        demote
      </button>
    </>
  );
}

describe("what a write refreshes", () => {
  beforeEach(() => signInAccount(1, "alice"));

  it.each(["remove", "demote"])(
    "%s also reloads the invitations: the inviter may no longer be a manager",
    async (button) => {
      let lists = 0;
      server.use(
        http.get(`${API}/workspaces/10/invitations`, () => {
          lists += 1;
          return HttpResponse.json(
            ok([invitationWire({ status: lists === 1 ? "PENDING" : "INVITER_REMOVED" })]),
          );
        }),
        http.delete(
          `${API}/workspaces/10/members/2`,
          () => new HttpResponse(null, { status: 204 }),
        ),
        http.patch(`${API}/workspaces/10/members/2`, () =>
          HttpResponse.json(ok({ user_id: 2, username: "bora", role: "MEMBER" })),
        ),
      );
      renderWithQuery(<Probe />);
      expect(await screen.findByText("PENDING")).toBeInTheDocument();

      await userEvent.setup().click(screen.getByRole("button", { name: button }));

      expect(await screen.findByText("INVITER_REMOVED")).toBeInTheDocument();
      await waitFor(() => expect(lists).toBe(2));
    },
  );
});

const useConvert = () => useConvertToCompanyMutation();
const useTransfer = () => useTransferOwnershipMutation();
const useStaff = () => useCreateStaffMutation();
const useInvite = () => useCreateInvitationMutation();
const useResend = () => useResendInvitationMutation();
const useReset = () => useResetMemberPasswordMutation();
const useRevoke = () => useRevokeInvitationMutation();

interface WriteCase {
  name: string;
  useWrite: () => { mutateAsync: (variables: never) => Promise<unknown> };
  variables: unknown;
  serve: () => ReturnType<typeof http.post>;
  reloads: (readonly unknown[])[];
}

/** The usage of the limits is reloaded after every write (members and invitations count). */
const USAGE = ["workspaces", "1", "usage", 10];
const withoutUsage = (keys: (readonly unknown[] | undefined)[]) =>
  keys.filter((key) => JSON.stringify(key) !== JSON.stringify(USAGE));

describe("the lists a successful write reloads", () => {
  beforeEach(() => signInAccount(1, "alice"));

  const members = memberKeys.members("1", 10);
  const invitations = memberKeys.invitations("1", 10);
  const workspaces = ["workspaces"];

  const cases: WriteCase[] = [
    {
      name: "converting to a company",
      useWrite: useConvert,
      variables: { workspaceId: 10 },
      serve: () =>
        http.post(`${API}/workspaces/10/convert-to-company`, () =>
          HttpResponse.json(
            ok({ id: 10, slug: "acme", name: "Acme", type: "COMPANY", projects: [] }),
          ),
        ),
      reloads: [workspaces],
    },
    {
      name: "transferring ownership",
      useWrite: useTransfer,
      variables: { workspaceId: 10, userId: 2 },
      serve: () =>
        http.post(
          `${API}/workspaces/10/transfer-ownership`,
          () => new HttpResponse(null, { status: 204 }),
        ),
      reloads: [members, workspaces],
    },
    {
      name: "creating a staff account",
      useWrite: useStaff,
      variables: {
        workspaceId: 10,
        input: { username: "staff.new", role: "MEMBER", projectRoles: [], temporaryPassword: "x" },
      },
      serve: () =>
        http.post(`${API}/workspaces/10/staff`, () =>
          HttpResponse.json(ok({ user_id: 9, username: "staff.new", role: "MEMBER" }), {
            status: 201,
          }),
        ),
      reloads: [members],
    },
    {
      name: "resetting a staff password",
      useWrite: useReset,
      variables: { workspaceId: 10, userId: 4, input: { temporaryPassword: "x" } },
      serve: () =>
        http.post(`${API}/workspaces/10/members/4/reset-password`, () =>
          HttpResponse.json(ok({ user_id: 4, username: "staff.one", role: "MEMBER" })),
        ),
      reloads: [members],
    },
    {
      name: "creating an invitation",
      useWrite: useInvite,
      variables: {
        workspaceId: 10,
        input: { email: "new@acme.com", role: "MEMBER", projectRoles: [], locale: "tr" },
      },
      serve: () =>
        http.post(`${API}/workspaces/10/invitations`, () =>
          HttpResponse.json(ok(invitationWire()), { status: 201 }),
        ),
      reloads: [invitations],
    },
    {
      name: "sending an invitation again",
      useWrite: useResend,
      variables: { workspaceId: 10, invitationId: 5 },
      serve: () =>
        http.post(`${API}/workspaces/10/invitations/5/resend`, () =>
          HttpResponse.json(ok(invitationWire())),
        ),
      reloads: [invitations],
    },
    {
      name: "revoking an invitation",
      useWrite: useRevoke,
      variables: { workspaceId: 10, invitationId: 5 },
      serve: () =>
        http.delete(
          `${API}/workspaces/10/invitations/5`,
          () => new HttpResponse(null, { status: 204 }),
        ),
      reloads: [invitations],
    },
  ];

  it.each(cases)(
    "$name reloads exactly what it changed",
    async ({ useWrite, variables, serve, reloads }) => {
      server.use(serve());
      const client = createTestQueryClient();
      const invalidate = vi.spyOn(client, "invalidateQueries");
      const { result } = renderHook(useWrite, { wrapper: queryWrapper(client) });

      await act(async () => {
        await result.current.mutateAsync(variables as never);
      });

      const reloaded = invalidate.mock.calls.map(([filters]) => filters?.queryKey);
      expect(withoutUsage(reloaded)).toEqual(reloads);
      expect(reloaded).toContainEqual(USAGE);
    },
  );

  it.each([
    ["PROJECT_NOT_FOUND", 404, [workspaces]],
    ["ALREADY_COMPANY", 409, [workspaces]],
    ["INVITATION_EXISTS", 409, [invitations]],
    ["ALREADY_MEMBER", 409, [members]],
  ])("a refusal as %s reloads the list it proves stale", async (code, status, reloads) => {
    server.use(
      http.post(`${API}/workspaces/10/invitations`, () =>
        HttpResponse.json(fail(code, "English"), { status }),
      ),
    );
    const client = createTestQueryClient();
    const invalidate = vi.spyOn(client, "invalidateQueries");
    const { result } = renderHook(() => useCreateInvitationMutation(), {
      wrapper: queryWrapper(client),
    });

    await act(async () => {
      await result.current
        .mutateAsync({
          workspaceId: 10,
          input: { email: "new@acme.com", role: "MEMBER", projectRoles: [], locale: "tr" },
        })
        .catch(() => undefined);
    });

    const reloaded = invalidate.mock.calls.map(([filters]) => filters?.queryKey);
    expect(withoutUsage(reloaded)).toEqual(reloads);
    expect(reloaded).toContainEqual(USAGE);
  });
});
