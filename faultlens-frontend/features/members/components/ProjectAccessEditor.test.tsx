import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { render, screen } from "@/test/rtl";
import type { ProjectRoleAssignment } from "../types/member.types";
import { workspace } from "../testing/fixtures";
import { ProjectAccessEditor } from "./ProjectAccessEditor";

const projects = workspace().projects;

describe("ProjectAccessEditor", () => {
  it("lists every project with its current level", () => {
    render(
      <ProjectAccessEditor
        projects={projects}
        value={[{ projectId: 101, role: "EDITOR" }]}
        onChange={vi.fn()}
        role="MEMBER"
      />,
    );
    expect(screen.getByLabelText("API Service için erişim")).toHaveValue("EDITOR");
    expect(screen.getByLabelText("Web App için erişim")).toHaveValue("NONE");
  });

  it("adds, changes and removes a project role", async () => {
    const onChange = vi.fn();
    const user = userEvent.setup();
    const { rerender } = render(
      <ProjectAccessEditor projects={projects} value={[]} onChange={onChange} role="MEMBER" />,
    );

    await user.selectOptions(screen.getByLabelText("Web App için erişim"), "VIEWER");
    expect(onChange).toHaveBeenLastCalledWith([{ projectId: 102, role: "VIEWER" }]);

    const held: ProjectRoleAssignment[] = [{ projectId: 102, role: "VIEWER" }];
    rerender(
      <ProjectAccessEditor projects={projects} value={held} onChange={onChange} role="MEMBER" />,
    );
    await user.selectOptions(screen.getByLabelText("Web App için erişim"), "NONE");
    expect(onChange).toHaveBeenLastCalledWith([]);
  });

  it.each(["ADMIN", "OWNER"] as const)("switches the choice off for a %s and says why", (role) => {
    render(<ProjectAccessEditor projects={projects} value={[]} onChange={vi.fn()} role={role} />);
    expect(screen.queryByRole("combobox")).not.toBeInTheDocument();
    expect(screen.getByText(/her projeye erişir/)).toBeInTheDocument();
    expect(screen.getAllByText("Tam erişim")).toHaveLength(2);
  });

  it("says so when the workspace has no project yet", () => {
    render(<ProjectAccessEditor projects={[]} value={[]} onChange={vi.fn()} role="MEMBER" />);
    expect(screen.getByText(/henüz proje yok/)).toBeInTheDocument();
  });
});
