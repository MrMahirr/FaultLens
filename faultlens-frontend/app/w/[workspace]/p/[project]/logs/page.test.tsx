import { screen } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import LogsPage from "./page";

let search = "";
const replace = vi.fn();

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace, push: vi.fn() }),
  usePathname: () => "/logs",
  useSearchParams: () => new URLSearchParams(search),
}));

const makeEntry = (id: number) => ({
  id,
  source_id: 1,
  group_id: null,
  severity: "ERROR",
  message: `Connection refused #${id}`,
  parsed_message: null,
  stack_trace: null,
  namespace: "prod",
  pod_name: "api-1",
  container_name: "api",
  service_name: "orders",
  cluster: "eu-1",
  timestamp: "2026-12-15T10:00:00Z",
});

describe("LogsPage", () => {
  beforeEach(() => {
    signInAs("VIEWER");
    search = "";
    replace.mockClear();
    server.use(http.get(`${API}/sources`, () => HttpResponse.json(ok([]))));
  });

  it("shows exact count and numbered pagination when total_elements is returned", async () => {
    server.use(
      http.get(`${API}/logs`, () =>
        HttpResponse.json(
          ok({
            content: [makeEntry(1), makeEntry(2)],
            page: 0,
            size: 100,
            total_elements: 250,
            total_pages: 3,
            has_next: true,
          }),
        ),
      ),
    );

    renderWithQuery(<LogsPage />);

    expect(await screen.findByText("250 log")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Sayfa 1" })).toHaveAttribute("aria-current", "page");
    expect(screen.getByRole("button", { name: "Sayfa 3" })).toBeInTheDocument();
  });

  it("uses hasNext-only pagination and range summary for uncounted text searches", async () => {
    search = "q=connection+refused";
    server.use(
      http.get(`${API}/logs`, () =>
        HttpResponse.json(
          ok({
            content: [makeEntry(1), makeEntry(2)],
            page: 0,
            size: 2,
            total_elements: null,
            total_pages: null,
            has_next: true,
          }),
        ),
      ),
    );

    renderWithQuery(<LogsPage />);

    expect(await screen.findByText("1–2 arası · daha fazla sonuç var")).toBeInTheDocument();
    expect(screen.getByText("Sayfa 1")).toHaveAttribute("aria-current", "page");
    expect(screen.getByRole("button", { name: "Önceki sayfa" })).toBeDisabled();
    const next = screen.getByRole("button", { name: "Sonraki sayfa" });
    expect(next).toBeEnabled();
    expect(screen.queryByRole("button", { name: "Sayfa 1" })).not.toBeInTheDocument();

    await userEvent.click(next);
    expect(replace).toHaveBeenCalledWith(expect.stringContaining("page=2"), { scroll: false });
  });

  it("shows range without 'more available' and disables next on the last text-search page", async () => {
    search = "q=timeout&page=2";
    server.use(
      http.get(`${API}/logs`, () =>
        HttpResponse.json(
          ok({
            content: [makeEntry(3)],
            page: 1,
            size: 2,
            total_elements: null,
            total_pages: null,
            has_next: false,
          }),
        ),
      ),
    );

    renderWithQuery(<LogsPage />);

    expect(await screen.findByText("3–3 arası gösteriliyor")).toBeInTheDocument();
    expect(screen.getByText("Sayfa 2")).toHaveAttribute("aria-current", "page");
    const prev = screen.getByRole("button", { name: "Önceki sayfa" });
    expect(prev).toBeEnabled();
    expect(screen.getByRole("button", { name: "Sonraki sayfa" })).toBeDisabled();

    await userEvent.click(prev);
    expect(replace).toHaveBeenCalledWith("/logs?q=timeout", { scroll: false });
  });

  it("hides pagination when a text search fits on page 1", async () => {
    search = "q=rare";
    server.use(
      http.get(`${API}/logs`, () =>
        HttpResponse.json(
          ok({
            content: [makeEntry(1)],
            page: 0,
            size: 100,
            total_elements: null,
            total_pages: null,
            has_next: false,
          }),
        ),
      ),
    );

    renderWithQuery(<LogsPage />);

    expect(await screen.findByText("1–1 arası gösteriliyor")).toBeInTheDocument();
    expect(screen.queryByRole("navigation", { name: "Sayfalama" })).not.toBeInTheDocument();
  });

  it("shows 0 logs and empty state when a text search has no matches", async () => {
    search = "q=nonexistent";
    server.use(
      http.get(`${API}/logs`, () =>
        HttpResponse.json(
          ok({
            content: [],
            page: 0,
            size: 100,
            total_elements: null,
            total_pages: null,
            has_next: false,
          }),
        ),
      ),
    );

    renderWithQuery(<LogsPage />);

    expect(await screen.findByText("0 log")).toBeInTheDocument();
    expect(screen.getByText("Bu filtrelere uygun log yok")).toBeInTheDocument();
    expect(screen.queryByRole("navigation", { name: "Sayfalama" })).not.toBeInTheDocument();
  });

  it("renders a retryable error state when the query fails", async () => {
    server.use(
      http.get(`${API}/logs`, () =>
        HttpResponse.json(
          { success: false, error: { code: "INTERNAL", message: "DB error", timestamp: "" } },
          { status: 500 },
        ),
      ),
    );

    renderWithQuery(<LogsPage />);

    expect(await screen.findByRole("alert")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Tekrar dene" })).toBeInTheDocument();
  });
});
