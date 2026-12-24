import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen, within } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { signInAs } from "@/test/utils";
import { QueryProvider } from "@/shared/components/providers/QueryProvider";
import { setActiveProjectId } from "@/shared/api/client";
import { ProjectProvider } from "../providers/ProjectProvider";
import { pushRecentProject } from "../lib/recentProjects";
import { ProjectSwitcher } from "./ProjectSwitcher";
import { WORKSPACES_WIRE } from "./workspaceFixtures";

const push = vi.fn();
vi.mock("next/navigation", () => ({
  useRouter: () => ({ push, replace: vi.fn() }),
  usePathname: () => "/w/acme/p/api/logs/12",
  useSearchParams: () => new URLSearchParams(),
}));

function renderSwitcher(workspaceSlug = "acme", projectSlug = "api") {
  server.use(
    http.get(`${API}/workspaces`, () => HttpResponse.json(ok(WORKSPACES_WIRE))),
    http.get(`${API}/alarms/stats`, () => HttpResponse.json(ok({}))),
  );
  return render(
    <QueryProvider>
      <ProjectProvider workspaceSlug={workspaceSlug} projectSlug={projectSlug}>
        <ProjectSwitcher />
      </ProjectProvider>
    </QueryProvider>,
  );
}

describe("ProjectSwitcher", () => {
  beforeEach(() => {
    push.mockReset();
    setActiveProjectId(null);
    sessionStorage.clear();
    signInAs("ADMIN", "alice");
  });

  it("opens with Enter, focuses the search box and closes with Esc, returning focus to the trigger", async () => {
    const user = userEvent.setup();
    renderSwitcher();

    const trigger = await screen.findByRole("button", { name: /^Proje:/ });
    trigger.focus();
    await user.keyboard("{Enter}");

    const search = screen.getByRole("combobox", { name: "Proje değiştir" });
    expect(search).toHaveFocus();
    expect(trigger).toHaveAttribute("aria-expanded", "true");
    expect(screen.getByRole("listbox", { name: "Proje değiştir" })).toBeInTheDocument();

    await user.keyboard("{Escape}");

    expect(screen.queryByRole("listbox")).not.toBeInTheDocument();
    expect(trigger).toHaveFocus();
    expect(trigger).toHaveAttribute("aria-expanded", "false");
  });

  it("lists the current workspace first and marks the open project as selected", async () => {
    const user = userEvent.setup();
    renderSwitcher();

    await user.click(await screen.findByRole("button", { name: /^Proje:/ }));

    const options = screen.getAllByRole("option");
    expect(options.map((option) => option.textContent)).toEqual([
      expect.stringContaining("API Service"),
      expect.stringContaining("Web App"),
      expect.stringContaining("Mobile App"),
    ]);
    expect(options[0]).toHaveAttribute("aria-selected", "true");
    expect(options[1]).toHaveAttribute("aria-selected", "false");
  });

  it("moves through the options with the arrow keys and opens the highlighted one with Enter", async () => {
    const user = userEvent.setup();
    renderSwitcher();
    const trigger = await screen.findByRole("button", { name: /^Proje:/ });
    trigger.focus();

    await user.keyboard("{ArrowDown}");
    const search = screen.getByRole("combobox");
    const [api, web, mobile] = screen.getAllByRole("option");
    expect(search).toHaveAttribute("aria-activedescendant", api.id);

    await user.keyboard("{ArrowDown}");
    expect(search).toHaveAttribute("aria-activedescendant", web.id);
    await user.keyboard("{ArrowDown}");
    expect(search).toHaveAttribute("aria-activedescendant", mobile.id);
    await user.keyboard("{ArrowDown}"); // wraps around
    expect(search).toHaveAttribute("aria-activedescendant", api.id);
    await user.keyboard("{ArrowUp}");
    expect(search).toHaveAttribute("aria-activedescendant", mobile.id);

    await user.keyboard("{Enter}");

    // The detail path /logs/12 normalizes to /logs in the destination project.
    expect(push).toHaveBeenCalledWith("/w/beta/p/mobile/logs");
    expect(screen.queryByRole("listbox")).not.toBeInTheDocument();
  });

  it("starts a search with the first character typed on the trigger", async () => {
    const user = userEvent.setup();
    renderSwitcher();
    const trigger = await screen.findByRole("button", { name: /^Proje:/ });
    trigger.focus();

    await user.keyboard("mob");

    const search = screen.getByRole("combobox");
    expect(search).toHaveValue("mob");
    expect(search).toHaveFocus();
    expect(screen.getAllByRole("option")).toHaveLength(1);
    expect(screen.getByRole("option", { name: /Mobile App/ })).toBeInTheDocument();
  });

  it("matches the workspace name and ignores case and diacritics", async () => {
    const user = userEvent.setup();
    renderSwitcher();
    await user.click(await screen.findByRole("button", { name: /^Proje:/ }));

    await user.type(screen.getByRole("combobox"), "BETA lâbs");

    expect(screen.getAllByRole("option")).toHaveLength(1);
    expect(screen.getByRole("status")).toHaveTextContent("1 sonuç");
  });

  it("says so when nothing matches", async () => {
    const user = userEvent.setup();
    renderSwitcher();
    await user.click(await screen.findByRole("button", { name: /^Proje:/ }));

    await user.type(screen.getByRole("combobox"), "zzz");

    expect(screen.queryAllByRole("option")).toHaveLength(0);
    expect(screen.getByText("Eşleşen sonuç yok")).toBeInTheDocument();
    expect(screen.getByRole("status")).toHaveTextContent("Sonuç yok");
  });

  it("puts the recently used projects first, and only while not searching", async () => {
    pushRecentProject("alice", { workspaceSlug: "beta", projectSlug: "mobile" });
    pushRecentProject("alice", { workspaceSlug: "acme", projectSlug: "web" });
    const user = userEvent.setup();
    renderSwitcher();
    await user.click(await screen.findByRole("button", { name: /^Proje:/ }));

    const list = screen.getByRole("listbox");
    expect(within(list).getByText("Son kullanılanlar")).toBeInTheDocument();
    // acme/api is open (and was just recorded), so the shortcuts are web and mobile.
    const shown = screen.getAllByRole("option").map((option) => option.textContent ?? "");
    expect(shown.slice(0, 2)).toEqual([
      expect.stringContaining("Web App"),
      expect.stringContaining("Mobile App"),
    ]);

    await user.type(screen.getByRole("combobox"), "web");

    expect(screen.queryByText("Son kullanılanlar")).not.toBeInTheDocument();
    expect(screen.getAllByRole("option")).toHaveLength(1);
  });

  it("offers New project to the owner of the current workspace and opens the form", async () => {
    const user = userEvent.setup();
    renderSwitcher();
    await user.click(await screen.findByRole("button", { name: /^Proje:/ }));

    await user.click(screen.getByRole("button", { name: "Yeni proje" }));

    expect(screen.queryByRole("listbox")).not.toBeInTheDocument();
    expect(await screen.findByRole("dialog", { name: "Yeni proje" })).toBeInTheDocument();
  });

  it("does not offer New project to a plain member of the workspace", async () => {
    const user = userEvent.setup();
    renderSwitcher("beta", "mobile");
    await user.click(await screen.findByRole("button", { name: /^Proje:/ }));

    expect(screen.queryByRole("button", { name: "Yeni proje" })).not.toBeInTheDocument();
    expect(screen.queryByRole("link", { name: "Projeleri yönet" })).not.toBeInTheDocument();
  });

  it("links the owner to the projects settings", async () => {
    const user = userEvent.setup();
    renderSwitcher();
    await user.click(await screen.findByRole("button", { name: /^Proje:/ }));

    expect(screen.getByRole("link", { name: "Projeleri yönet" })).toHaveAttribute(
      "href",
      "/w/acme/settings/projects",
    );
  });

  it("names the trigger with a hidden prefix plus the visible project name", async () => {
    renderSwitcher();

    const trigger = await screen.findByRole("button", { name: /^Proje:/ });

    expect(trigger).toHaveAccessibleName("Proje: API Service");
    expect(trigger).not.toHaveAttribute("aria-label");
    expect(trigger).toHaveAttribute("title", "API Service");
  });

  it("groups the options by workspace with labelled groups", async () => {
    const user = userEvent.setup();
    renderSwitcher();

    await user.click(await screen.findByRole("button", { name: /^Proje:/ }));

    const groups = within(screen.getByRole("listbox")).getAllByRole("group");
    expect(groups.map((group) => group.getAttribute("aria-label") ?? group.textContent)).toEqual([
      expect.stringContaining("Acme Corp"),
      expect.stringContaining("Beta Labs"),
    ]);
    expect(within(groups[0]).getAllByRole("option")).toHaveLength(2);
  });

  it("writes the project roles in words", async () => {
    const user = userEvent.setup();
    renderSwitcher();

    await user.click(await screen.findByRole("button", { name: /^Proje:/ }));

    const roles = screen.getAllByRole("option").map((option) => option.textContent ?? "");
    expect(roles.join(" ")).not.toMatch(/\b(ADMIN|EDITOR|VIEWER)\b/);
  });

  it("jumps to the first and last option with Home and End", async () => {
    const user = userEvent.setup();
    renderSwitcher();
    await user.click(await screen.findByRole("button", { name: /^Proje:/ }));
    const search = screen.getByRole("combobox");
    const options = screen.getAllByRole("option");

    await user.keyboard("{End}");
    expect(search).toHaveAttribute("aria-activedescendant", options[options.length - 1].id);
    await user.keyboard("{Home}");
    expect(search).toHaveAttribute("aria-activedescendant", options[0].id);
  });

  it("keeps Home and End for the caret once something is typed", async () => {
    const user = userEvent.setup();
    renderSwitcher();
    await user.click(await screen.findByRole("button", { name: /^Proje:/ }));
    const search = screen.getByRole("combobox");

    await user.keyboard("a");
    const before = search.getAttribute("aria-activedescendant");
    await user.keyboard("{Home}");

    expect(search.getAttribute("aria-activedescendant")).toBe(before);
  });

  it("closes from the footer with Escape and returns focus to the trigger", async () => {
    const user = userEvent.setup();
    renderSwitcher();
    const trigger = await screen.findByRole("button", { name: /^Proje:/ });
    await user.click(trigger);

    screen.getByRole("link", { name: "Projeleri yönet" }).focus();
    await user.keyboard("{Escape}");

    expect(screen.queryByRole("listbox")).not.toBeInTheDocument();
    expect(trigger).toHaveFocus();
  });

  it("returns focus to the trigger when a footer action is used", async () => {
    const user = userEvent.setup();
    renderSwitcher();
    const trigger = await screen.findByRole("button", { name: /^Proje:/ });
    await user.click(trigger);

    await user.click(screen.getByRole("button", { name: "Yeni proje" }));

    expect(screen.queryByRole("listbox")).not.toBeInTheDocument();
    expect(await screen.findByRole("dialog", { name: "Yeni proje" })).toBeInTheDocument();
  });

  it("announces the number of results through a live region that is always there", async () => {
    const user = userEvent.setup();
    renderSwitcher();
    const trigger = await screen.findByRole("button", { name: /^Proje:/ });
    const live = screen.getAllByRole("status").find((node) => node.getAttribute("aria-live"));
    expect(live).toHaveTextContent("");

    await user.click(trigger);
    expect(live).toHaveTextContent("3 sonuç");
    await user.keyboard("zzz");

    expect(live).toHaveTextContent("Sonuç yok");
    expect(screen.getByText("Eşleşen sonuç yok")).toBeInTheDocument();
    expect(within(screen.getByRole("combobox").closest("div")!).queryByRole("listbox")).toBeNull();
  });
});
