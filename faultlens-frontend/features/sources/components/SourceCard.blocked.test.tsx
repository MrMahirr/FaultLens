import { screen, waitFor } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { API, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import type { HostSourcePermission } from "../lib/hostSources";
import type { LogSourceDto } from "../types/source.types";
import { SourceCard } from "./SourceCard";
import { SourceDetailModal } from "./SourceDetailModal";

let policy: HostSourcePermission | null = { allowHostSources: false };
vi.mock("../hooks/useHostSourcePolicy", () => ({ useHostSourcePolicy: () => policy }));

const docker = {
  id: 7,
  name: "orders-api",
  type: "DOCKER",
  config: "{}",
  enabled: true,
  health: "ERROR",
  lastError: "SOURCE_TYPE_NOT_ALLOWED",
  lastErrorAt: new Date().toISOString(),
} as unknown as LogSourceDto;

beforeEach(() => {
  policy = { allowHostSources: false };
  signInAs("ADMIN");
  vi.spyOn(toast, "success").mockImplementation(() => "");
  vi.spyOn(toast, "error").mockImplementation(() => "");
});

describe("a source whose type the workspace does not allow", () => {
  it("stays visible with a localized reason instead of the raw collector text", () => {
    renderWithQuery(<SourceCard source={docker} index={0} />);

    expect(screen.getByText("orders-api")).toBeInTheDocument();
    expect(screen.getByTestId("source-blocked")).toHaveTextContent(
      "Bu çalışma alanında kullanılamıyor.",
    );
    expect(screen.queryByTestId("source-last-error")).not.toBeInTheDocument();
    expect(screen.queryByText(/SOURCE_TYPE_NOT_ALLOWED/)).not.toBeInTheDocument();
  });

  it("offers disable and delete, but not edit or test", async () => {
    const user = userEvent.setup();
    renderWithQuery(<SourceCard source={docker} index={0} />);

    expect(screen.queryByRole("button", { name: "Test" })).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Kaynak işlemleri" }));
    expect(screen.getByRole("menuitem", { name: "Devre Dışı Bırak" })).toBeInTheDocument();
    expect(screen.getByRole("menuitem", { name: "Sil" })).toBeInTheDocument();
    expect(screen.queryByRole("menuitem", { name: "Düzenle" })).not.toBeInTheDocument();
  });

  it("does not offer enabling once it is disabled", async () => {
    const user = userEvent.setup();
    renderWithQuery(<SourceCard source={{ ...docker, enabled: false }} index={0} />);

    await user.click(screen.getByRole("button", { name: "Kaynak işlemleri" }));
    expect(screen.queryByRole("menuitem", { name: "Etkinleştir" })).not.toBeInTheDocument();
    expect(screen.queryByRole("menuitem", { name: "Düzenle" })).not.toBeInTheDocument();
    expect(screen.getByRole("menuitem", { name: "Sil" })).toBeInTheDocument();
  });

  it("is blocked by the missing permission alone, before the collector reports anything", () => {
    renderWithQuery(
      <SourceCard source={{ ...docker, health: "IDLE", lastError: null }} index={0} />,
    );
    expect(screen.getByTestId("source-blocked")).toBeInTheDocument();
  });

  it("is not blocked in a permitted workspace", () => {
    policy = { allowHostSources: true };
    renderWithQuery(
      <SourceCard source={{ ...docker, health: "IDLE", lastError: null }} index={0} />,
    );
    expect(screen.queryByTestId("source-blocked")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Test" })).toBeInTheDocument();
  });

  it("offers edit, enable and test once the permission is granted, despite a stale last_error", async () => {
    policy = { allowHostSources: true };
    const user = userEvent.setup();
    const stale = { ...docker, enabled: false, lastError: "SOURCE_TYPE_NOT_ALLOWED: old" };
    renderWithQuery(<SourceCard source={stale} index={0} />);

    expect(screen.queryByTestId("source-blocked")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Test" })).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Kaynak işlemleri" }));
    expect(screen.getByRole("menuitem", { name: "Etkinleştir" })).toBeInTheDocument();
    expect(screen.getByRole("menuitem", { name: "Düzenle" })).toBeInTheDocument();
  });

  it("shows no raw code when the error has no timestamp", () => {
    renderWithQuery(
      <SourceCard
        source={
          {
            ...docker,
            type: "SSH",
            lastError: "SSH_TARGET_NOT_ALLOWED: x",
            lastErrorAt: null,
          } as unknown as LogSourceDto
        }
        index={0}
      />,
    );
    const text = screen.getByTestId("source-last-error").textContent ?? "";
    expect(text).toContain("Bu SSH adresi bulunamadı veya");
    expect(text).not.toContain("SSH_TARGET_NOT_ALLOWED");
  });

  it("is not called blocked while the workspace is still unknown", () => {
    policy = null;
    renderWithQuery(
      <SourceCard source={{ ...docker, health: "IDLE", lastError: null }} index={0} />,
    );
    expect(screen.queryByTestId("source-blocked")).not.toBeInTheDocument();
  });

  it("explains itself in the detail view", () => {
    renderWithQuery(<SourceDetailModal isOpen onClose={vi.fn()} source={docker} />);
    expect(screen.getByTestId("source-blocked")).toBeInTheDocument();
  });
});

describe("a private SSH target", () => {
  const ssh = {
    ...docker,
    type: "SSH",
    lastError: "SSH_TARGET_NOT_ALLOWED",
  } as unknown as LogSourceDto;

  it("shows a localized reason and keeps the source editable", async () => {
    const user = userEvent.setup();
    renderWithQuery(<SourceCard source={ssh} index={0} />);

    expect(screen.queryByTestId("source-blocked")).not.toBeInTheDocument();
    expect(screen.getByTestId("source-last-error")).toHaveTextContent(
      "Bu SSH adresi bulunamadı veya",
    );
    await user.click(screen.getByRole("button", { name: "Kaynak işlemleri" }));
    expect(screen.getByRole("menuitem", { name: "Düzenle" })).toBeInTheDocument();
  });
});

describe("enabling a refused source", () => {
  it("shows the localized text of the error code", async () => {
    policy = { allowHostSources: true };
    const user = userEvent.setup();
    server.use(
      http.post(`${API}/sources/7/enable`, () =>
        HttpResponse.json(
          { success: false, error: { code: "SOURCE_TYPE_NOT_ALLOWED", message: "English raw" } },
          { status: 403 },
        ),
      ),
    );
    renderWithQuery(
      <SourceCard source={{ ...docker, enabled: false, lastError: null }} index={0} />,
    );

    await user.click(screen.getByRole("button", { name: "Kaynak işlemleri" }));
    await user.click(screen.getByRole("menuitem", { name: "Etkinleştir" }));

    await waitFor(() =>
      expect(toast.error).toHaveBeenCalledWith(
        "Bu kaynak türü bu çalışma alanında kullanılamıyor.",
      ),
    );
  });
});

describe("a source changed by someone else", () => {
  const changed = () =>
    HttpResponse.json(
      { success: false, error: { code: "SOURCE_CHANGED", message: "English raw" } },
      { status: 409 },
    );

  it("toasts the localized text on enable and reloads the list", async () => {
    policy = { allowHostSources: true };
    const user = userEvent.setup();
    server.use(http.post(`${API}/sources/7/enable`, changed));
    const { client } = renderWithQuery(
      <SourceCard source={{ ...docker, enabled: false, lastError: null }} index={0} />,
    );
    const invalidate = vi.spyOn(client, "invalidateQueries");

    await user.click(screen.getByRole("button", { name: "Kaynak işlemleri" }));
    await user.click(screen.getByRole("menuitem", { name: "Etkinleştir" }));

    await waitFor(() =>
      expect(toast.error).toHaveBeenCalledWith(
        "Kaynak bu sırada başka biri tarafından değiştirildi; kaydedilmedi. Sayfayı yenileyip tekrar deneyin.",
      ),
    );
    expect(invalidate).toHaveBeenCalled();
  });
});
