import { expect } from "@playwright/test";
import type { Locale } from "../../../i18n/config";
import { answerWith } from "../mocks";
import { recordHelp } from "../recorder";
import { createDemoUser } from "./demo";
import { addedSourceCard, mockSavedSource, openSources, sourcesUi } from "./sources";

const SOURCE_NAME: Record<Locale, string> = { tr: "Web sunucusu", en: "Web server" };

/** Passes the form's check and is obviously no key; assembled so secret scanners stay quiet. */
const PLACEHOLDER_KEY = [
  ["-----BEGIN OPENSSH", "PRIVATE KEY-----"].join(" "),
  "EXAMPLE-ONLY-PASTE-YOUR-OWN-KEY-HERE",
  ["-----END OPENSSH", "PRIVATE KEY-----"].join(" "),
].join("\n");

/** Made up, in the shape of an OpenSSH SHA256 fingerprint. */
const HOST_KEY = {
  host_key_fingerprint: "SHA256:ExampleFingerprintOnlyForTheHelpVideo012345",
  host_key_type: "ssh-ed25519",
};

recordHelp("source-ssh", {
  setup: ({ api, locale }) => createDemoUser(api, locale),

  async prepare({ mocks }) {
    await mocks.on(
      "POST",
      /\/api\/v1\/sources\/test-config$/,
      (route) =>
        answerWith(route, {
          connected: false,
          ...HOST_KEY,
          error_code: "HOST_KEY_UNVERIFIED",
          error_message: "Host key not verified",
        }),
      (route) => answerWith(route, { connected: true, ...HOST_KEY }),
    );
    await mockSavedSource(mocks);
  },

  open: openSources,

  async run({ page, locale, t, step, point, type, pause }) {
    const ui = sourcesUi(page, t);
    const { dialog } = ui;
    const host = dialog.getByLabel(t("sources.wizard.ssh.host"));
    const username = dialog.getByLabel(t("sources.wizard.username"));
    // The chosen option, so that the resting pointer does not hover over the other one.
    const chosen = (name: string) =>
      dialog.getByRole("radiogroup", { name }).getByRole("radio", { checked: true });
    const key = dialog.getByLabel(t("sources.wizard.ssh.privateKey"));
    const path = dialog.getByLabel(t("sources.wizard.logFilePath"));
    const panel = dialog.getByTestId("ssh-host-key-panel");
    const command = dialog.getByTestId("ssh-keygen-command");
    const confirm = dialog
      .locator("label")
      .filter({ hasText: t("sources.wizard.ssh.confirmFingerprint") });
    const verify = dialog.getByRole("button", { name: t("sources.wizard.ssh.verifyAndTestAuth") });

    await step("type", ui.add);
    await ui.add.click();
    await point(ui.typeCard("SSH"));
    await pause(1_200);
    await ui.typeCard("SSH").click();

    await step("host", ui.name, 600);
    await type(ui.name, SOURCE_NAME[locale]);
    await point(host);
    await type(host, "server.example.com");
    await point(dialog.getByLabel(t("sources.wizard.ssh.port")));
    await pause(600);
    await point(username);
    await type(username, "logreader");
    await pause(600);

    await step("auth", chosen(t("sources.wizard.ssh.authMethod")));
    await point(key);
    await key.fill(PLACEHOLDER_KEY);
    await pause(2_600);

    await step("read", chosen(t("sources.wizard.ssh.readMode")));
    await point(path);
    await type(path, "/var/log/app/app.log");
    await pause(600);
    await point(ui.next);
    await pause(700);
    await ui.next.click();

    await step("fingerprint", ui.test, 800);
    await ui.test.click();
    await point(panel);
    await pause(1_800);
    await point(command);
    await pause(1_600);
    await point(confirm);
    await confirm.getByRole("checkbox").check();
    await pause(600);

    await step("save", verify, 900);
    await verify.click();
    await expect(ui.testOk).toBeVisible();
    await point(ui.save);
    await pause(700);
    await ui.save.click();
    await point(await addedSourceCard(page, t, SOURCE_NAME[locale]));
  },
});
