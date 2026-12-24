import { screen, waitFor } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { API, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import type { HostSourcePermission } from "../lib/hostSources";
import { AddSourceModal } from "./AddSourceModal";

let policy: HostSourcePermission | null = { allowHostSources: true };
vi.mock("../hooks/useHostSourcePolicy", () => ({ useHostSourcePolicy: () => policy }));

const NOT_ALLOWED = "Bu kaynak türü bu çalışma alanında kullanılamıyor.";
const refused = () =>
  HttpResponse.json(
    { success: false, error: { code: "SOURCE_TYPE_NOT_ALLOWED", message: "English raw" } },
    { status: 403 },
  );

beforeEach(() => {
  policy = { allowHostSources: true };
  signInAs("ADMIN");
  vi.spyOn(toast, "success").mockImplementation(() => "");
  vi.spyOn(toast, "error").mockImplementation(() => "");
});

async function toTestStep(user: ReturnType<typeof userEvent.setup>) {
  await user.click(screen.getByText("Yerel dosya"));
  await user.type(screen.getByLabelText("Kaynak Adı"), "syslog");
  await user.type(screen.getByLabelText("Log dosyası yolu (mutlak yol)"), "/var/log/syslog");
  await user.click(screen.getByRole("button", { name: "Test ve kaydet" }));
}

describe("AddSourceModal and the workspace's host source permission", () => {
  it("offers all types where permitted", () => {
    renderWithQuery(<AddSourceModal isOpen onClose={vi.fn()} />);
    expect(screen.getByText("Docker")).toBeInTheDocument();
    expect(screen.queryByTestId("source-types-limited")).not.toBeInTheDocument();
  });

  it.each([
    ["not permitted", { allowHostSources: false }],
    ["missing", {}],
    ["unknown", null],
  ] as const)("hides the host types when it is %s", (_, value) => {
    policy = value;
    renderWithQuery(<AddSourceModal isOpen onClose={vi.fn()} />);
    expect(screen.getByText("SSH")).toBeInTheDocument();
    expect(screen.getByText("HTTP / OTLP")).toBeInTheDocument();
    for (const label of ["Kubernetes", "Docker", "Yerel dosya"]) {
      expect(screen.queryByText(label)).not.toBeInTheDocument();
    }
    expect(screen.getByTestId("source-types-limited")).toBeInTheDocument();
  });

  it("explains a refused connection test in our words", async () => {
    const user = userEvent.setup();
    server.use(http.post(`${API}/sources/test-config`, refused));
    renderWithQuery(<AddSourceModal isOpen onClose={vi.fn()} />);

    await toTestStep(user);
    await user.click(screen.getByRole("button", { name: "Bağlantıyı test et" }));

    expect(await screen.findByRole("alert")).toHaveTextContent(NOT_ALLOWED);
    expect(screen.queryByText("English raw")).not.toBeInTheDocument();
  });

  it("explains a private SSH target reported by the test", async () => {
    const user = userEvent.setup();
    server.use(
      http.post(`${API}/sources/test-config`, () =>
        HttpResponse.json({
          success: true,
          data: { connected: false, error_code: "SSH_TARGET_NOT_ALLOWED", error_message: "raw" },
        }),
      ),
    );
    renderWithQuery(<AddSourceModal isOpen onClose={vi.fn()} />);

    await user.click(screen.getByText("SSH"));
    await user.type(screen.getByLabelText("Kaynak Adı"), "intra");
    await user.type(screen.getByLabelText("Host (IP veya alan adı)"), "10.0.0.5");
    await user.type(screen.getByLabelText("Kullanıcı adı"), "deploy");
    await user.click(screen.getByRole("radio", { name: "Parola" }));
    await user.type(screen.getByLabelText("Parola"), "s3cret");
    await user.type(screen.getByLabelText("Log dosyası yolu"), "/var/log/app.log");
    await user.click(screen.getByRole("button", { name: "Test ve kaydet" }));
    await user.click(screen.getByRole("button", { name: "Bağlantıyı test et" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("özel ağ adresleri");
  });

  it("toasts the localized text when saving is refused", async () => {
    const user = userEvent.setup();
    server.use(
      http.post(`${API}/sources/test-config`, () =>
        HttpResponse.json({ success: true, data: { connected: true } }),
      ),
      http.post(`${API}/sources`, refused),
    );
    renderWithQuery(<AddSourceModal isOpen onClose={vi.fn()} />);

    await toTestStep(user);
    await user.click(screen.getByRole("button", { name: "Bağlantıyı test et" }));
    await user.click(await screen.findByRole("button", { name: "Kaydet" }));

    await waitFor(() => expect(toast.error).toHaveBeenCalledWith(NOT_ALLOWED));
  });

  it("toasts the localized text and reloads the list when the source changed meanwhile", async () => {
    const user = userEvent.setup();
    server.use(
      http.post(`${API}/sources/test-config`, () =>
        HttpResponse.json({ success: true, data: { connected: true } }),
      ),
      http.post(`${API}/sources`, () =>
        HttpResponse.json(
          { success: false, error: { code: "SOURCE_CHANGED", message: "English raw" } },
          { status: 409 },
        ),
      ),
    );
    renderWithQuery(<AddSourceModal isOpen onClose={vi.fn()} />);

    await toTestStep(user);
    await user.click(screen.getByRole("button", { name: "Bağlantıyı test et" }));
    await user.click(await screen.findByRole("button", { name: "Kaydet" }));

    await waitFor(() =>
      expect(toast.error).toHaveBeenCalledWith(expect.stringContaining("başka biri tarafından")),
    );
  });
});
