import { screen, waitFor } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { API, ok, server } from "@/test/msw/server";
import { MESSAGES } from "@/messages";
import { renderWithQuery, signInAs } from "@/test/utils";
import { LogSourceType } from "@/shared/types/common.types";
import type { LogSourceDto } from "../types/source.types";
import { AddSourceModal } from "./AddSourceModal";
import { hostKeyVerifyCommand, SshHostKeyPanel } from "./SshHostKeyPanel";

const FP_A = "SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU";
const FP_B = "SHA256:9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0";
const SAMPLE_KEY =
  "-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaC1rZXktdjEAAAAA\n-----END OPENSSH PRIVATE KEY-----";

beforeEach(() => {
  signInAs("ADMIN");
  window.matchMedia = vi.fn().mockImplementation((query: string) => ({
    matches: false,
    media: query,
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
  }));
  vi.spyOn(toast, "success").mockImplementation(() => "");
  vi.spyOn(toast, "error").mockImplementation(() => "");
});

describe("AddSourceModal SSH wizard", () => {
  it("validates file path and container ID inline and supports switching auth/read modes", async () => {
    const user = userEvent.setup();
    renderWithQuery(<AddSourceModal isOpen onClose={vi.fn()} />);

    await user.click(screen.getByText("SSH"));

    await user.type(screen.getByLabelText("Kaynak Adı"), "prod-ssh");
    await user.type(screen.getByLabelText("Host (IP veya alan adı)"), "10.0.0.5");
    await user.type(screen.getByLabelText("Kullanıcı adı"), "deploy");

    // Reject file path instead of PEM key content
    const keyArea = screen.getByLabelText("Özel anahtar (PEM / OpenSSH)");
    await user.type(keyArea, "/root/.ssh/id_ed25519");
    expect(screen.getByRole("alert")).toHaveTextContent("PEM veya OpenSSH");

    const nextBtn = screen.getByRole("button", { name: "Test ve kaydet" });
    expect(nextBtn).toBeDisabled();

    // Switch to password auth
    await user.click(screen.getByRole("radio", { name: "Parola" }));
    await user.type(screen.getByLabelText("Parola"), "s3cret");

    // Unsafe path injection attempt shows inline error and keeps Next disabled
    const pathInput = screen.getByLabelText("Log dosyası yolu");
    await user.type(pathInput, "/var/log/app.log; rm -rf /");
    expect(screen.getByRole("alert")).toHaveTextContent("Mutlak yol");
    expect(nextBtn).toBeDisabled();

    // Switch to Docker container mode
    await user.click(screen.getByRole("radio", { name: "Docker container" }));
    const containerInput = screen.getByLabelText("Container ID veya adı");
    await user.type(containerInput, "-bad;id");
    expect(screen.getByRole("alert")).toHaveTextContent("Harf veya rakamla");
    expect(nextBtn).toBeDisabled();

    await user.clear(containerInput);
    await user.type(containerInput, "f5d04ee310af");
    expect(nextBtn).toBeEnabled();
  });

  it("probes fingerprint, requires confirmation checkbox, authenticates, and saves with fingerprint", async () => {
    const user = userEvent.setup();
    const testConfigs: Record<string, string>[] = [];
    let savedConfig: Record<string, string> | null = null;

    server.use(
      http.post(`${API}/sources/test-config`, async ({ request }) => {
        const body = (await request.json()) as { config: string };
        const cfg = JSON.parse(body.config) as Record<string, string>;
        testConfigs.push(cfg);
        if (!cfg.hostKeyFingerprint) {
          return HttpResponse.json({
            success: true,
            data: {
              connected: false,
              host_key_fingerprint: FP_A,
              host_key_type: "ssh-ed25519",
              error_code: "HOST_KEY_UNVERIFIED",
              error_message: "Server host key is not yet confirmed",
            },
          });
        }
        return HttpResponse.json({
          success: true,
          data: {
            connected: true,
            host_key_fingerprint: FP_A,
            host_key_type: "ssh-ed25519",
          },
        });
      }),
      http.post(`${API}/sources`, async ({ request }) => {
        const body = (await request.json()) as { config: string; name: string; type: string };
        savedConfig = JSON.parse(body.config) as Record<string, string>;
        return HttpResponse.json(
          {
            success: true,
            data: { id: 42, name: body.name, type: body.type, config: body.config, enabled: true },
          },
          { status: 201 },
        );
      }),
    );

    const onClose = vi.fn();
    renderWithQuery(<AddSourceModal isOpen onClose={onClose} />);

    await user.click(screen.getByText("SSH"));
    await user.type(screen.getByLabelText("Kaynak Adı"), "docker-box");
    await user.type(screen.getByLabelText("Host (IP veya alan adı)"), "10.0.0.12");
    await user.type(screen.getByLabelText("Kullanıcı adı"), "deploy");
    await user.click(screen.getByLabelText("Özel anahtar (PEM / OpenSSH)"));
    await user.paste(SAMPLE_KEY);
    await user.click(screen.getByRole("radio", { name: "Docker container" }));
    await user.type(screen.getByLabelText("Container ID veya adı"), "f5d04ee310af");

    await user.click(screen.getByRole("button", { name: "Test ve kaydet" }));

    // Step 3: Save disabled before testing
    const saveBtn = screen.getByRole("button", { name: "Kaydet" });
    expect(saveBtn).toBeDisabled();

    // First test probes fingerprint without sending hostKeyFingerprint
    await user.click(screen.getByRole("button", { name: "Bağlantıyı test et" }));

    expect(await screen.findByTestId("ssh-server-fingerprint")).toHaveTextContent(FP_A);
    expect(screen.getByText("ssh-ed25519")).toBeInTheDocument();
    expect(
      screen.getByText("ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub"),
    ).toBeInTheDocument();
    expect(saveBtn).toBeDisabled();

    // Confirm fingerprint and verify authentication
    const checkbox = screen.getByRole("checkbox", { name: "Bu parmak izini doğruladım" });
    await user.click(checkbox);
    await user.click(screen.getByRole("button", { name: "Doğrula ve girişi test et" }));

    await waitFor(() => expect(saveBtn).toBeEnabled());
    expect(testConfigs).toHaveLength(2);
    expect(testConfigs[0].hostKeyFingerprint).toBeUndefined();
    expect(testConfigs[1].hostKeyFingerprint).toBe(FP_A);

    // Unchecking confirmation disables Save again
    await user.click(checkbox);
    expect(saveBtn).toBeDisabled();
    await user.click(checkbox);
    expect(saveBtn).toBeEnabled();

    await user.click(saveBtn);
    await waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(savedConfig).toMatchObject({
      host: "10.0.0.12",
      port: "22",
      username: "deploy",
      mode: "docker",
      containerId: "f5d04ee310af",
      hostKeyFingerprint: FP_A,
    });
    expect(savedConfig!.privateKey).toContain("BEGIN OPENSSH PRIVATE KEY");
  });

  it("shows mismatch warning and keeps stored masked key when editing an existing SSH source", async () => {
    const user = userEvent.setup();
    let updatedPayload: Record<string, string> | null = null;
    let testCalls = 0;

    const existing: LogSourceDto = {
      id: 9,
      name: "legacy-ssh",
      type: LogSourceType.SSH,
      config: JSON.stringify({
        host: "10.0.0.9",
        port: "2222",
        username: "ops",
        privateKey: "••••••••",
        passphrase: "••••••••",
        hostKeyFingerprint: FP_A,
        mode: "file",
        logFilePath: "/var/log/app.log",
      }),
      enabled: true,
      createdAt: "2026-01-01T00:00:00Z",
      lastSeenAt: "2026-01-01T00:00:00Z",
    };

    server.use(
      http.post(`${API}/sources/9/test`, async ({ request }) => {
        testCalls += 1;
        const body = (await request.json()) as { config: string };
        const cfg = JSON.parse(body.config) as Record<string, string>;
        if (cfg.hostKeyFingerprint === FP_A) {
          return HttpResponse.json({
            success: true,
            data: {
              connected: false,
              host_key_fingerprint: FP_B,
              host_key_type: "ssh-ed25519",
              error_code: "HOST_KEY_MISMATCH",
              error_message: "HOST_KEY_MISMATCH",
            },
          });
        }
        return HttpResponse.json({
          success: true,
          data: {
            connected: true,
            host_key_fingerprint: FP_B,
            host_key_type: "ssh-ed25519",
          },
        });
      }),
      http.put(`${API}/sources/9`, async ({ request }) => {
        const body = (await request.json()) as { config: string };
        updatedPayload = JSON.parse(body.config) as Record<string, string>;
        return HttpResponse.json({ success: true, data: { ...existing, config: body.config } });
      }),
    );

    const onClose = vi.fn();
    renderWithQuery(<AddSourceModal isOpen onClose={onClose} editingSource={existing} />);

    // Prefilled in edit mode, showing stored key badge
    expect(screen.getByText("Kayıtlı anahtar korunuyor")).toBeInTheDocument();
    expect(screen.getByLabelText("Host (IP veya alan adı)")).toHaveValue("10.0.0.9");
    expect(screen.getByLabelText("Port")).toHaveValue("2222");

    // Proceed to Step 3 without re-entering private key
    await user.click(screen.getByRole("button", { name: "Test ve kaydet" }));
    await user.click(screen.getByRole("button", { name: "Bağlantıyı test et" }));

    // Mismatch alert shown with both expected and observed fingerprints
    const mismatchAlert = await screen.findByTestId("ssh-host-key-mismatch");
    expect(mismatchAlert).toHaveTextContent(FP_A);
    expect(screen.getByTestId("ssh-server-fingerprint")).toHaveTextContent(FP_B);
    expect(screen.getByRole("button", { name: "Kaydet" })).toBeDisabled();

    // Confirm rotated fingerprint and re-test
    await user.click(screen.getByRole("checkbox", { name: "Bu yeni parmak izini doğruladım" }));
    await user.click(screen.getByRole("button", { name: "Doğrula ve girişi test et" }));

    await waitFor(() => expect(screen.getByRole("button", { name: "Kaydet" })).toBeEnabled());
    await user.click(screen.getByRole("button", { name: "Kaydet" }));

    await waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(testCalls).toBe(2);
    expect(updatedPayload).toMatchObject({
      host: "10.0.0.9",
      port: "2222",
      privateKey: "••••••••",
      passphrase: "••••••••",
      hostKeyFingerprint: FP_B,
      mode: "file",
      logFilePath: "/var/log/app.log",
    });
  });

  it.each(["host", "port", "username"] as const)(
    "clears stored SSH secrets when %s changes in edit mode",
    async (field) => {
      const user = userEvent.setup();
      const existing: LogSourceDto = {
        id: 12,
        name: "stored-ssh",
        type: LogSourceType.SSH,
        config: JSON.stringify({
          host: "93.184.216.34",
          port: "22",
          username: "deploy",
          privateKey: "••••••••",
          passphrase: "••••••••",
          hostKeyFingerprint: FP_A,
          mode: "file",
          logFilePath: "/var/log/app.log",
        }),
        enabled: true,
        createdAt: "2026-01-01T00:00:00Z",
        lastSeenAt: "2026-01-01T00:00:00Z",
      };

      renderWithQuery(<AddSourceModal isOpen onClose={vi.fn()} editingSource={existing} />);

      const nextBtn = screen.getByRole("button", { name: "Test ve kaydet" });
      expect(screen.getByText("Kayıtlı anahtar korunuyor")).toBeInTheDocument();
      expect(nextBtn).toBeEnabled();

      if (field === "host") {
        const input = screen.getByLabelText("Host (IP veya alan adı)");
        await user.clear(input);
        await user.type(input, "198.51.100.20");
      } else if (field === "port") {
        const input = screen.getByLabelText("Port");
        await user.clear(input);
        await user.type(input, "2222");
      } else {
        const input = screen.getByLabelText("Kullanıcı adı");
        await user.clear(input);
        await user.type(input, "ops");
      }

      // Stored key/passphrase indicators are cleared and Next is disabled until credentials are re-entered
      expect(screen.queryByText("Kayıtlı anahtar korunuyor")).not.toBeInTheDocument();
      expect(nextBtn).toBeDisabled();

      // Re-entering a private key re-enables Next
      await user.click(screen.getByLabelText("Özel anahtar (PEM / OpenSSH)"));
      await user.paste(SAMPLE_KEY);
      expect(nextBtn).toBeEnabled();
    },
  );

  it("clears stored password when host changes in edit mode", async () => {
    const user = userEvent.setup();
    const existing: LogSourceDto = {
      id: 13,
      name: "pw-ssh",
      type: LogSourceType.SSH,
      config: JSON.stringify({
        host: "93.184.216.34",
        port: "22",
        username: "deploy",
        password: "••••••••",
        hostKeyFingerprint: FP_A,
        mode: "file",
        logFilePath: "/var/log/app.log",
      }),
      enabled: true,
      createdAt: "2026-01-01T00:00:00Z",
      lastSeenAt: "2026-01-01T00:00:00Z",
    };

    renderWithQuery(<AddSourceModal isOpen onClose={vi.fn()} editingSource={existing} />);
    const nextBtn = screen.getByRole("button", { name: "Test ve kaydet" });
    expect(nextBtn).toBeEnabled();

    const hostInput = screen.getByLabelText("Host (IP veya alan adı)");
    await user.clear(hostInput);
    await user.type(hostInput, "198.51.100.99");

    expect(nextBtn).toBeDisabled();
    await user.type(screen.getByLabelText("Parola"), "fresh-password");
    expect(nextBtn).toBeEnabled();
  });

  it("builds ssh-keygen verification hint from the observed host key type", () => {
    expect(hostKeyVerifyCommand("ssh-ed25519")).toBe(
      "ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub",
    );
    expect(hostKeyVerifyCommand("ecdsa-sha2-nistp256")).toBe(
      "ssh-keygen -lf /etc/ssh/ssh_host_ecdsa_key.pub",
    );
    expect(hostKeyVerifyCommand("ssh-rsa")).toBe("ssh-keygen -lf /etc/ssh/ssh_host_rsa_key.pub");
    expect(hostKeyVerifyCommand("rsa-sha2-512")).toBe(
      "ssh-keygen -lf /etc/ssh/ssh_host_rsa_key.pub",
    );

    renderWithQuery(
      <SshHostKeyPanel
        observedFingerprint={FP_A}
        observedKeyType="ecdsa-sha2-nistp256"
        expectedFingerprint={null}
        isMismatch={false}
        isVerified={false}
        confirmed={false}
        onConfirmChange={vi.fn()}
      />,
    );
    expect(screen.getByTestId("ssh-keygen-command")).toHaveTextContent(
      "ssh-keygen -lf /etc/ssh/ssh_host_ecdsa_key.pub",
    );
  });

  it("drops test and create mutation variables from React Query cache after modal unmounts (gcTime: 0)", async () => {
    const user = userEvent.setup();
    server.use(
      http.post(`${API}/sources/test-config`, () =>
        HttpResponse.json({
          success: true,
          data: {
            connected: true,
            host_key_fingerprint: FP_A,
            host_key_type: "ssh-rsa",
          },
        }),
      ),
    );

    const { client, unmount } = renderWithQuery(<AddSourceModal isOpen onClose={vi.fn()} />);

    await user.click(screen.getByText("SSH"));
    await user.type(screen.getByLabelText("Kaynak Adı"), "ephemeral-ssh");
    await user.type(screen.getByLabelText("Host (IP veya alan adı)"), "93.184.216.34");
    await user.type(screen.getByLabelText("Kullanıcı adı"), "deploy");
    await user.click(screen.getByRole("radio", { name: "Parola" }));
    await user.type(screen.getByLabelText("Parola"), "never-keep-in-cache");
    await user.type(screen.getByLabelText("Log dosyası yolu"), "/var/log/app.log");

    await user.click(screen.getByRole("button", { name: "Test ve kaydet" }));
    await user.click(screen.getByRole("button", { name: "Bağlantıyı test et" }));
    await screen.findByTestId("ssh-server-fingerprint");

    unmount();

    await waitFor(() => {
      const serialized = JSON.stringify(
        client
          .getMutationCache()
          .getAll()
          .map((m) => m.state),
      );
      expect(serialized).not.toContain("never-keep-in-cache");
    });
  });

  it("updates the help topic for each wizard step, source type, and edit mode", async () => {
    const user = userEvent.setup();
    server.use(http.get(`${API}/workspaces`, () => HttpResponse.json(ok([]))));

    const { unmount } = renderWithQuery(<AddSourceModal isOpen onClose={vi.fn()} />);

    const chooseLabel = `Yardım: ${MESSAGES.tr.help.topics["source-choose"].title}`;
    const httpLabel = `Yardım: ${MESSAGES.tr.help.topics["source-http"].title}`;
    const sshLabel = `Yardım: ${MESSAGES.tr.help.topics["source-ssh"].title}`;
    const hostLabel = `Yardım: ${MESSAGES.tr.help.topics["source-host"].title}`;

    // Step 1 shows the type-selection guide.
    expect(screen.getByRole("button", { name: chooseLabel })).toBeInTheDocument();

    // Selecting HTTP switches to the HTTP guide; going back returns to source-choose.
    await user.click(screen.getByText("HTTP / OTLP"));
    expect(screen.getByRole("button", { name: httpLabel })).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Geri" }));
    expect(screen.getByRole("button", { name: chooseLabel })).toBeInTheDocument();

    // Selecting SSH switches to the SSH guide and opens its panel on click.
    await user.click(screen.getByText("SSH"));
    const sshHelp = screen.getByRole("button", { name: sshLabel });
    await user.click(sshHelp);
    expect(
      screen.getByRole("dialog", { name: MESSAGES.tr.help.topics["source-ssh"].title }),
    ).toBeInTheDocument();

    unmount();

    // Editing a host source opens directly on step 2 with the host-source guide.
    const existingDocker: LogSourceDto = {
      id: 14,
      name: "local-docker",
      type: LogSourceType.DOCKER,
      config: JSON.stringify({ containerId: "web-1" }),
      enabled: true,
      createdAt: "2026-01-01T00:00:00Z",
      lastSeenAt: "2026-01-01T00:00:00Z",
    };
    renderWithQuery(<AddSourceModal isOpen onClose={vi.fn()} editingSource={existingDocker} />);
    expect(screen.getByRole("button", { name: hostLabel })).toBeInTheDocument();
  });
});
