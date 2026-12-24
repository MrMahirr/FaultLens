import { describe, expect, it, vi } from "vitest";
import { render } from "@/test/rtl";
import { SidebarRoleBadge } from "./SidebarRoleBadge";

let mockProject: { role: string | null } | null = null;
let mockWorkspace: { role: string } | null = null;

vi.mock("@/features/workspaces/providers/ProjectProvider", () => ({
  useOptionalProject: () => mockProject,
}));
vi.mock("@/features/workspaces/hooks/useActiveWorkspace", () => ({
  useActiveWorkspace: () => mockWorkspace,
}));
vi.mock("@/features/auth/hooks/useCan", () => ({ useRole: () => "VIEWER" }));

describe("SidebarRoleBadge", () => {
  it("renders nothing, never a missing-key path, when the project role is unknown", () => {
    mockProject = { role: null };
    mockWorkspace = { role: "MEMBER" };
    const { container } = render(<SidebarRoleBadge />);
    expect(container).toBeEmptyDOMElement();
  });

  it("shows the workspace owner role even without a project role", () => {
    mockProject = { role: null };
    mockWorkspace = { role: "OWNER" };
    const { container } = render(<SidebarRoleBadge />);
    expect(container).toHaveTextContent("Sahip");
  });

  it("falls back to the global role outside a project", () => {
    mockProject = null;
    mockWorkspace = null;
    const { container } = render(<SidebarRoleBadge />);
    expect(container).toHaveTextContent("İzleyici");
  });
});
