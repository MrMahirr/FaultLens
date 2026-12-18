import { describe, expect, it, vi } from "vitest";
import { render, screen } from "@/test/rtl";
import { workspace } from "@/features/members/testing/fixtures";
import { WorkspaceSettingsNav } from "./WorkspaceSettingsNav";

vi.mock("next/navigation", () => ({ usePathname: () => "/w/acme/settings/members" }));
vi.mock("../providers/WorkspaceSettingsProvider", () => ({
  useSettingsWorkspace: () => workspace(),
}));

describe("WorkspaceSettingsNav", () => {
  it("says what each number beside a tab counts, for a screen reader", () => {
    render(<WorkspaceSettingsNav counts={{ members: 3, invitations: 1 }} />);

    expect(screen.getByRole("link", { name: /Üyeler.*3 üye/ })).toBeInTheDocument();
    expect(
      screen.getByRole("link", { name: /Bekleyen davetler.*1 bekleyen davet/ }),
    ).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /Projeler.*2 proje/ })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /Üyeler/ })).toHaveAttribute("aria-current", "page");
  });
});
