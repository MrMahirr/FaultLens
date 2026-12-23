import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it } from "vitest";
import { screen, within } from "@/test/rtl";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import type { Workspace } from "../../types/workspace.types";
import { WorkspaceUsageCard } from "./WorkspaceUsageCard";

const workspace = (role: Workspace["role"] = "OWNER"): Workspace => ({
  id: 10,
  slug: "acme",
  name: "Acme Corp",
  type: "COMPANY",
  role,
  managed: false,
  allowHostSources: true,
  projects: [],
});

const meter = (used: number | null, limit: number | null) => ({ used, limit });

/** Wire format (snake_case) of GET /workspaces/10/usage. */
const usage = (over: Record<string, unknown> = {}) => ({
  unlimited: false,
  resets_at: "2026-12-21T00:00:00Z",
  daily_lines: meter(1000, 10000),
  projects: meter(1, 5),
  members: meter(2, 10),
  sources: meter(1, 10),
  ...over,
});

function serveUsage(body: unknown, status = 200) {
  server.use(
    http.get(`${API}/workspaces/10/usage`, () =>
      status === 200
        ? HttpResponse.json(ok(body))
        : HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status }),
    ),
  );
}

const rowOf = (name: string) => screen.getByText(name).closest("li") as HTMLElement;

describe("WorkspaceUsageCard", () => {
  beforeEach(() => signInAs("ADMIN", "alice"));

  it("shows a calm meter with true numbers and an accessible value text", async () => {
    serveUsage(usage());
    renderWithQuery(<WorkspaceUsageCard workspace={workspace()} />);

    const lines = await screen.findByText("Bugünkü log satırı");
    const row = lines.closest("li")!;
    expect(row).toHaveAttribute("data-level", "calm");
    expect(within(row).getByTestId("usage-dailyLines-numbers")).toHaveTextContent("1.000 / 10.000");
    const meterEl = within(row).getByRole("meter", { name: "Bugünkü log satırı" });
    expect(meterEl).toHaveAttribute("aria-valuenow", "1000");
    expect(meterEl).toHaveAttribute("aria-valuemax", "10000");
    expect(meterEl).toHaveAttribute("aria-valuetext", expect.stringContaining("%10 kullanıldı"));
    expect(within(row).getByText(/Sıfırlanma:/)).toBeInTheDocument();
    expect(
      within(row).getByText("Bir log kaydının başlayan her 4 KB'ı bir satır sayılır."),
    ).toBeInTheDocument();
    expect(screen.queryByText(/log istekleri reddediliyor/)).not.toBeInTheDocument();
    expect(within(rowOf("Üyeler")).getByText("Bekleyen davetler de sayılır.")).toBeInTheDocument();
  });

  it("warns in words from 80 %", async () => {
    serveUsage(usage({ projects: meter(4, 5) }));
    renderWithQuery(<WorkspaceUsageCard workspace={workspace()} />);

    await screen.findByText("Projeler");
    const row = rowOf("Projeler");
    expect(row).toHaveAttribute("data-level", "warning");
    expect(within(row).getByText(/dolmak üzere/)).toBeInTheDocument();
  });

  it("says full in words, caps the bar when over the limit and explains the refused logs", async () => {
    serveUsage(usage({ daily_lines: meter(12000, 10000), sources: meter(10, 10) }));
    renderWithQuery(<WorkspaceUsageCard workspace={workspace()} />);

    await screen.findByText("Kaynaklar");
    const lines = rowOf("Bugünkü log satırı");
    expect(lines).toHaveAttribute("data-level", "full");
    expect(within(lines).getByTestId("usage-dailyLines-numbers")).toHaveTextContent(
      "12.000 / 10.000",
    );
    expect(within(lines).getByText("Limitin üzerinde")).toBeInTheDocument();
    const meterEl = within(lines).getByRole("meter");
    expect(meterEl).toHaveAttribute("aria-valuenow", "10000");
    expect(meterEl.firstElementChild).toHaveStyle({ width: "100%" });
    expect(within(rowOf("Kaynaklar")).getByText("Limit doldu")).toBeInTheDocument();
    expect(
      screen.getByText(/log istekleri reddediliyor.*SSH ve dosya kaynakları/),
    ).toBeInTheDocument();
  });

  it("has no bar for unlimited, only numbers and the label", async () => {
    serveUsage(
      usage({
        unlimited: true,
        daily_lines: meter(1234, null),
        projects: meter(3, null),
        members: meter(2, null),
        sources: meter(1, null),
      }),
    );
    renderWithQuery(<WorkspaceUsageCard workspace={workspace()} />);

    await screen.findByText("Projeler");
    expect(screen.queryByRole("meter")).not.toBeInTheDocument();
    const lines = rowOf("Bugünkü log satırı");
    expect(within(lines).getByTestId("usage-dailyLines-numbers")).toHaveTextContent("1.234");
    expect(within(lines).getByText("Sınırsız")).toBeInTheDocument();
    expect(within(lines).queryByText(/Sıfırlanma/)).not.toBeInTheDocument();
    expect(
      within(lines).getByText("Bir log kaydının başlayan her 4 KB'ı bir satır sayılır."),
    ).toBeInTheDocument();
  });

  it("says the counter is unavailable instead of showing 0", async () => {
    serveUsage(usage({ daily_lines: meter(null, 10000) }));
    renderWithQuery(<WorkspaceUsageCard workspace={workspace()} />);

    await screen.findByText("Projeler");
    const lines = rowOf("Bugünkü log satırı");
    expect(lines).toHaveAttribute("data-level", "unknown");
    expect(within(lines).getByText(/okunamıyor/)).toBeInTheDocument();
    expect(within(lines).getByTestId("usage-dailyLines-numbers")).not.toHaveTextContent(/^0/);
    expect(within(lines).queryByRole("meter")).not.toBeInTheDocument();
  });

  it("shows an error with a retry that loads the numbers", async () => {
    serveUsage(null, 500);
    renderWithQuery(<WorkspaceUsageCard workspace={workspace()} />);

    expect(await screen.findByRole("alert")).toHaveTextContent("Kullanım yüklenemedi.");
    serveUsage(usage());
    await userEvent.setup().click(screen.getByRole("button", { name: "Tekrar dene" }));

    expect(await screen.findByText("Projeler")).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("is not shown to a plain member and asks nothing", () => {
    let asked = false;
    server.use(
      http.get(`${API}/workspaces/10/usage`, () => {
        asked = true;
        return HttpResponse.json(ok(usage()));
      }),
    );
    const { container } = renderWithQuery(<WorkspaceUsageCard workspace={workspace("MEMBER")} />);

    expect(container).toBeEmptyDOMElement();
    expect(asked).toBe(false);
  });
});
