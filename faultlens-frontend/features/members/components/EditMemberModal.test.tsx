import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor } from "@/test/rtl";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { member, memberWire, signInAccount, workspace } from "../testing/fixtures";
import { buildMemberUpdate, EditMemberModal } from "./EditMemberModal";

describe("buildMemberUpdate", () => {
  const plain = member({ projectRoles: [{ projectId: 101, role: "VIEWER" }] });

  it("sends nothing when nothing changed", () => {
    expect(buildMemberUpdate(plain, "MEMBER", [{ projectId: 101, role: "VIEWER" }])).toEqual({});
  });

  it("sends only the access when only the access changed", () => {
    expect(buildMemberUpdate(plain, "MEMBER", [{ projectId: 101, role: "EDITOR" }])).toEqual({
      projectRoles: [{ projectId: 101, role: "EDITOR" }],
    });
  });

  it("sends only the role for a promotion to admin (admins reach every project)", () => {
    expect(buildMemberUpdate(plain, "ADMIN", plain.projectRoles)).toEqual({ role: "ADMIN" });
  });

  it("sends the role and the access for a demotion to member", () => {
    const admin = member({ role: "ADMIN" });
    expect(buildMemberUpdate(admin, "MEMBER", [{ projectId: 102, role: "VIEWER" }])).toEqual({
      role: "MEMBER",
      projectRoles: [{ projectId: 102, role: "VIEWER" }],
    });
  });
});

describe("EditMemberModal", () => {
  beforeEach(() => signInAccount(1, "alice"));

  it("keeps Save off until something changes, then sends the change", async () => {
    let body: unknown;
    server.use(
      http.patch(`${API}/workspaces/10/members/2`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(ok(memberWire()));
      }),
    );
    const onClose = vi.fn();
    renderWithQuery(
      <EditMemberModal workspace={workspace()} member={member()} onClose={onClose} />,
    );
    const user = userEvent.setup();

    expect(screen.getByRole("button", { name: "Kaydet" })).toBeDisabled();
    await user.selectOptions(screen.getByLabelText("API Service için erişim"), "VIEWER");
    await user.click(screen.getByRole("button", { name: "Kaydet" }));

    await waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(body).toEqual({ project_roles: [{ project_id: 101, role: "VIEWER" }] });
  });

  it("explains a refusal in words", async () => {
    server.use(
      http.patch(`${API}/workspaces/10/members/2`, () =>
        HttpResponse.json(fail("ADMIN_PROTECTED", "Admins cannot"), { status: 403 }),
      ),
    );
    renderWithQuery(
      <EditMemberModal workspace={workspace()} member={member()} onClose={vi.fn()} />,
    );
    const user = userEvent.setup();

    await user.selectOptions(screen.getByLabelText("Çalışma alanı rolü"), "ADMIN");
    await user.click(screen.getByRole("button", { name: "Kaydet" }));

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Bir yöneticiye yalnızca sahip işlem yapabilir.");
    expect(alert).not.toHaveTextContent("Admins cannot");
  });

  it("leaves a project that was deleted meanwhile out of the update", async () => {
    let body: unknown;
    server.use(
      http.patch(`${API}/workspaces/10/members/2`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(ok(memberWire()));
      }),
    );
    const onClose = vi.fn();
    const both = member({
      projectRoles: [
        { projectId: 101, role: "VIEWER" },
        { projectId: 102, role: "VIEWER" },
      ],
    });
    const { rerender } = renderWithQuery(
      <EditMemberModal workspace={workspace()} member={both} onClose={onClose} />,
    );
    const user = userEvent.setup();

    // "Web App" is deleted while the form is open, and the workspace list reloads without it.
    rerender(
      <EditMemberModal
        workspace={workspace({
          projects: [{ id: 101, slug: "api", name: "API Service", role: "ADMIN" }],
        })}
        member={both}
        onClose={onClose}
      />,
    );
    await user.selectOptions(screen.getByLabelText("API Service için erişim"), "EDITOR");
    await user.click(screen.getByRole("button", { name: "Kaydet" }));

    await waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(body).toEqual({ project_roles: [{ project_id: 101, role: "EDITOR" }] });
  });

  describe("access to a project this form has never listed", () => {
    // Another admin created project 103 and gave bora access; this admin's workspace list predates it.
    const withUnlisted = member({
      projectRoles: [
        { projectId: 101, role: "VIEWER" },
        { projectId: 103, role: "EDITOR" },
      ],
    });

    function serveUpdate() {
      const seen: { body: unknown } = { body: null };
      server.use(
        http.patch(`${API}/workspaces/10/members/2`, async ({ request }) => {
          seen.body = await request.json();
          return HttpResponse.json(ok(memberWire()));
        }),
      );
      return seen;
    }

    it("keeps Save off when nothing was touched, and says the hidden access is kept", () => {
      renderWithQuery(
        <EditMemberModal workspace={workspace()} member={withUnlisted} onClose={vi.fn()} />,
      );

      expect(screen.getByRole("button", { name: "Kaydet" })).toBeDisabled();
      expect(screen.getByText(/burada gösterilmeyen projelere de erişimi var/)).toBeInTheDocument();
    });

    it("does not show the note when every project of the member is listed", () => {
      renderWithQuery(
        <EditMemberModal
          workspace={workspace()}
          member={member({ projectRoles: [{ projectId: 101, role: "VIEWER" }] })}
          onClose={vi.fn()}
        />,
      );
      expect(screen.queryByText(/burada gösterilmeyen projelere/)).not.toBeInTheDocument();
    });

    it("still sends that access when something else changes", async () => {
      const seen = serveUpdate();
      const onClose = vi.fn();
      renderWithQuery(
        <EditMemberModal workspace={workspace()} member={withUnlisted} onClose={onClose} />,
      );
      const user = userEvent.setup();

      await user.selectOptions(screen.getByLabelText("API Service için erişim"), "EDITOR");
      await user.click(screen.getByRole("button", { name: "Kaydet" }));

      await waitFor(() => expect(onClose).toHaveBeenCalled());
      expect(seen.body).toEqual({
        project_roles: [
          { project_id: 103, role: "EDITOR" },
          { project_id: 101, role: "EDITOR" },
        ],
      });
    });

    it("drops the access of a project that was listed when the form opened and disappears from the list", async () => {
      const seen = serveUpdate();
      const onClose = vi.fn();
      const both = member({
        projectRoles: [
          { projectId: 101, role: "VIEWER" },
          { projectId: 102, role: "VIEWER" },
        ],
      });
      const { rerender } = renderWithQuery(
        <EditMemberModal workspace={workspace()} member={both} onClose={onClose} />,
      );
      const user = userEvent.setup();
      const withoutWebApp = workspace({
        projects: [{ id: 101, slug: "api", name: "API Service", role: "ADMIN" }],
      });

      rerender(<EditMemberModal workspace={withoutWebApp} member={both} onClose={onClose} />);

      // Nothing was touched, so nothing is offered to save, and no "hidden access" is claimed.
      expect(screen.getByRole("button", { name: "Kaydet" })).toBeDisabled();
      expect(screen.queryByText(/burada gösterilmeyen projelere/)).not.toBeInTheDocument();
      await user.selectOptions(screen.getByLabelText("API Service için erişim"), "EDITOR");
      await user.click(screen.getByRole("button", { name: "Kaydet" }));
      await waitFor(() => expect(onClose).toHaveBeenCalled());
      expect(seen.body).toEqual({ project_roles: [{ project_id: 101, role: "EDITOR" }] });
    });

    it("keeps access to a project that shows up in the list later, then drops it if it vanishes", async () => {
      const seen = serveUpdate();
      const onClose = vi.fn();
      const { rerender } = renderWithQuery(
        <EditMemberModal workspace={workspace()} member={withUnlisted} onClose={onClose} />,
      );
      const user = userEvent.setup();
      const project103 = { id: 103, slug: "mobile", name: "Mobile", role: "ADMIN" as const };

      rerender(
        <EditMemberModal
          workspace={workspace({ projects: [...workspace().projects, project103] })}
          member={withUnlisted}
          onClose={onClose}
        />,
      );
      expect(screen.getByLabelText("Mobile için erişim")).toHaveValue("EDITOR");
      expect(screen.queryByText(/burada gösterilmeyen projelere/)).not.toBeInTheDocument();

      rerender(<EditMemberModal workspace={workspace()} member={withUnlisted} onClose={onClose} />);
      await user.selectOptions(screen.getByLabelText("API Service için erişim"), "EDITOR");
      await user.click(screen.getByRole("button", { name: "Kaydet" }));
      await waitFor(() => expect(onClose).toHaveBeenCalled());
      expect(seen.body).toEqual({ project_roles: [{ project_id: 101, role: "EDITOR" }] });
    });
  });
});
