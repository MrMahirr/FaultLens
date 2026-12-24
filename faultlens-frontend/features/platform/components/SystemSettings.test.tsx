import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { SystemSettings } from "./SystemSettings";

const settings = (companyProjects = 20) => ({
  log_retention_days: 30,
  default_engine: "rule",
  language: "tr",
  ai_available: false,
  quotas: {
    personal: { daily_lines: 1000, projects: 3, members: 1, sources: 5 },
    company: { daily_lines: 100000, projects: companyProjects, members: 50, sources: 100 },
  },
});

let stored = settings();
let bodies: Record<string, unknown>[] = [];

beforeEach(() => {
  signInAs("ADMIN", "root");
  vi.spyOn(toast, "success").mockImplementation(() => "");
  vi.spyOn(toast, "error").mockImplementation(() => "");
  stored = settings();
  bodies = [];
  server.use(
    http.get(`${API}/platform/settings`, () => HttpResponse.json(ok(stored))),
    http.put(`${API}/platform/settings`, async ({ request }) => {
      const body = (await request.json()) as {
        quotas?: { company?: { projects?: number } };
      };
      bodies.push(body as Record<string, unknown>);
      stored = settings(body.quotas?.company?.projects ?? 20);
      return HttpResponse.json(ok(stored));
    }),
  );
});

const field = (kind: "Kişisel" | "Firma", label: string) => {
  const group = screen.getByRole("group", { name: new RegExp(`^${kind}`) });
  return group.querySelector(`input[id$="${label}"]`) as HTMLInputElement;
};

describe("SystemSettings limits", () => {
  it("shows personal and company limits and says that lowering deletes nothing", async () => {
    renderWithQuery(<SystemSettings />);

    expect(await screen.findByText("Çalışma alanı başına limitler")).toBeInTheDocument();
    expect(field("Kişisel", "dailyLines")).toHaveValue("1000");
    expect(field("Kişisel", "dailyLines")).toHaveAccessibleDescription(
      "Bir log kaydının başlayan her 4 KB'ı bir satır sayılır.",
    );
    expect(field("Firma", "dailyLines")).toHaveAccessibleDescription(
      "Bir log kaydının başlayan her 4 KB'ı bir satır sayılır.",
    );
    expect(
      screen.getAllByText("Bir log kaydının başlayan her 4 KB'ı bir satır sayılır."),
    ).toHaveLength(2);
    expect(field("Firma", "members")).toHaveValue("50");
    expect(screen.getByText(/hiçbir şeyi silmez/)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Değişiklikleri kaydet" })).toBeDisabled();
  });

  it("validates next to the field and blocks saving", async () => {
    const user = userEvent.setup();
    renderWithQuery(<SystemSettings />);
    await screen.findByText("Çalışma alanı başına limitler");

    const projects = field("Kişisel", "projects");
    await user.clear(projects);
    expect(screen.getByText("Bir sayı girin.")).toBeInTheDocument();
    await user.type(projects, "0");
    expect(screen.getByText("En az 1 olmalı.")).toBeInTheDocument();
    await user.clear(projects);
    await user.type(projects, "2.5");
    expect(screen.getByText("Tam sayı girin.")).toBeInTheDocument();
    expect(projects).toHaveAttribute("aria-invalid", "true");
    expect(screen.getByRole("button", { name: "Değişiklikleri kaydet" })).toBeDisabled();
  });

  it("sends only the changed limit and shows the saved value after the form restarts", async () => {
    const user = userEvent.setup();
    renderWithQuery(<SystemSettings />);
    await screen.findByText("Çalışma alanı başına limitler");

    const projects = field("Firma", "projects");
    await user.clear(projects);
    await user.type(projects, "35");
    await user.click(screen.getByRole("button", { name: "Değişiklikleri kaydet" }));

    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({
      log_retention_days: 30,
      default_engine: "rule",
      language: "tr",
      quotas: { company: { projects: 35 } },
    });
    await waitFor(() => expect(field("Firma", "projects")).toHaveValue("35"));
    expect(screen.getByRole("button", { name: "Değişiklikleri kaydet" })).toBeDisabled();
  });
});
