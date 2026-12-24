import { screen, within } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { MESSAGES } from "@/messages";
import { API, ok, server } from "@/test/msw/server";
import { renderInProject, renderWithQuery, signInAs } from "@/test/utils";
import AlarmsPage from "./page";

const originalMatchMedia = window.matchMedia;

describe("AlarmsPage", () => {
  beforeEach(() => {
    window.matchMedia = vi.fn().mockImplementation((query: string) => ({
      matches: true,
      media: query,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
    }));
    server.use(
      http.get(`${API}/alarms`, () =>
        HttpResponse.json(
          ok({ content: [], page: 0, size: 20, total_elements: 0, total_pages: 0 }),
        ),
      ),
      http.get(`${API}/alarms/stats`, () =>
        HttpResponse.json(ok({ active: 0, open_critical: 0, acknowledged: 0, resolved: 0 })),
      ),
      http.get(`${API}/alarms/rules`, () => HttpResponse.json(ok([]))),
      http.get(`${API}/sources`, () => HttpResponse.json(ok([]))),
    );
  });

  afterEach(() => {
    window.matchMedia = originalMatchMedia;
    sessionStorage.clear();
    useAuthStore.setState({ token: null, user: null });
  });

  it("switches the header help topic with the tab without changing the h1 name", async () => {
    signInAs("EDITOR");
    const user = userEvent.setup();
    renderWithQuery(<AlarmsPage />);

    const triageLabel = `Yardım: ${MESSAGES.tr.help.topics["alarm-triage"].title}`;
    const ruleLabel = `Yardım: ${MESSAGES.tr.help.topics["alarm-rule"].title}`;

    const heading = screen.getByRole("heading", { level: 1, name: MESSAGES.tr.alarms.title });
    expect(heading).toHaveAccessibleName(MESSAGES.tr.alarms.title);

    const triageHelp = screen.getByRole("button", { name: triageLabel });
    expect(heading).not.toContainElement(triageHelp);
    expect(screen.queryByRole("button", { name: ruleLabel })).not.toBeInTheDocument();

    await user.click(screen.getByRole("tab", { name: MESSAGES.tr.alarms.tabs.rules }));
    expect(screen.getByRole("button", { name: ruleLabel })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: triageLabel })).not.toBeInTheDocument();

    await user.click(screen.getByRole("tab", { name: MESSAGES.tr.alarms.tabs.alarms }));
    expect(screen.getByRole("button", { name: triageLabel })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: ruleLabel })).not.toBeInTheDocument();
  });

  it("shows the help button to a viewer without edit rights on both tabs", async () => {
    signInAs("VIEWER");
    const user = userEvent.setup();
    renderInProject(<AlarmsPage />, "VIEWER");

    const triageTopic = MESSAGES.tr.help.topics["alarm-triage"];
    const helpButton = await screen.findByRole("button", { name: `Yardım: ${triageTopic.title}` });
    expect(
      screen.queryByRole("button", { name: MESSAGES.tr.alarms.newRule }),
    ).not.toBeInTheDocument();

    await user.click(helpButton);

    const dialog = screen.getByRole("dialog", { name: triageTopic.title });
    expect(within(dialog).getByRole("note")).toHaveTextContent(MESSAGES.tr.help.ui.roleNotice.edit);

    await user.click(within(dialog).getByRole("button", { name: MESSAGES.tr.help.ui.close }));
    await user.click(screen.getByRole("tab", { name: MESSAGES.tr.alarms.tabs.rules }));
    expect(
      screen.getByRole("button", {
        name: `Yardım: ${MESSAGES.tr.help.topics["alarm-rule"].title}`,
      }),
    ).toBeInTheDocument();
  });

  it("updates an open docked help panel when switching tabs", async () => {
    signInAs("EDITOR");
    const user = userEvent.setup();
    renderWithQuery(<AlarmsPage />);

    const triageTopic = MESSAGES.tr.help.topics["alarm-triage"];
    const ruleTopic = MESSAGES.tr.help.topics["alarm-rule"];

    await user.click(screen.getByRole("button", { name: `Yardım: ${triageTopic.title}` }));
    expect(screen.getByRole("dialog", { name: triageTopic.title })).toHaveTextContent(
      triageTopic.summary,
    );

    await user.click(screen.getByRole("tab", { name: MESSAGES.tr.alarms.tabs.rules }));
    expect(screen.getAllByRole("dialog")).toHaveLength(1);
    expect(screen.getByRole("dialog", { name: ruleTopic.title })).toHaveTextContent(
      ruleTopic.summary,
    );
    expect(screen.queryByRole("dialog", { name: triageTopic.title })).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: `Yardım: ${ruleTopic.title}` })).toHaveAttribute(
      "aria-expanded",
      "true",
    );

    await user.click(screen.getByRole("tab", { name: MESSAGES.tr.alarms.tabs.alarms }));
    expect(screen.getAllByRole("dialog")).toHaveLength(1);
    expect(screen.getByRole("dialog", { name: triageTopic.title })).toHaveTextContent(
      triageTopic.summary,
    );
  });
});
