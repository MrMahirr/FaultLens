import { IntlWrapper, screen, waitFor, within } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MESSAGES } from "@/messages";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { NotificationSettings } from "./NotificationSettings";

const stored = {
  email_enabled: true,
  slack_enabled: false,
  slack_webhook: null,
  webhook_enabled: false,
  webhook_url: null,
  push_enabled: false,
  mobile_enabled: false,
  email: "ops@example.com",
  email_available: true,
  email_verified: true,
};

beforeEach(() => {
  vi.spyOn(toast, "success").mockImplementation(() => "");
  vi.spyOn(toast, "error").mockImplementation(() => "");
});

describe("NotificationSettings (SMTP + webhook)", () => {
  it("shows where alarm e-mails go and sends the test to that address", async () => {
    let tested = 0;
    server.use(
      http.get(`${API}/settings/notifications`, () => HttpResponse.json(ok(stored))),
      http.post(`${API}/settings/notifications/test/email`, () => {
        tested += 1;
        return HttpResponse.json(ok("Test e-postası ops@example.com adresine gönderildi."));
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<NotificationSettings />);

    expect(await screen.findByText("ops@example.com")).toBeInTheDocument();
    expect(screen.queryByText(/Service ID/)).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Test e-postası gönder" }));
    await waitFor(() => expect(tested).toBe(1));
  });

  it.each([
    [
      "email",
      "en",
      "EMAIL_DELIVERY_FAILED",
      "The email could not be sent. Check the server's SMTP settings.",
    ],
    ["email", "en", "SOMETHING_NEW", "The email could not be sent."],
    [
      "slack",
      "en",
      "SLACK_DELIVERY_FAILED",
      "The test message could not be sent. Check the webhook URL.",
    ],
    ["webhook", "en", "WEBHOOK_DELIVERY_FAILED", "The webhook request failed (no 2xx answer)."],
    ["push", "tr", "RATE_LIMITED", "Çok fazla test isteği gönderildi. Daha sonra tekrar deneyin."],
  ] as const)(
    "shows a failed %s test in %s, never the server's text (%s)",
    async (channel, locale, code, text) => {
      server.use(
        http.get(`${API}/settings/notifications`, () =>
          HttpResponse.json(
            ok({
              ...stored,
              slack_enabled: true,
              slack_webhook: "https://hooks.slack.com/services/saved",
              webhook_enabled: true,
              webhook_url: "https://hooks.example.com/saved",
              push_enabled: true,
            }),
          ),
        ),
        http.post(`${API}/settings/notifications/test/${channel}`, () =>
          HttpResponse.json(
            { success: false, error: { code, message: "Sunucudan gelen metin" } },
            { status: 400 },
          ),
        ),
      );
      const user = userEvent.setup();
      renderWithQuery(
        <IntlWrapper locale={locale}>
          <NotificationSettings />
        </IntlWrapper>,
      );

      await screen.findByText("ops@example.com");
      await user.click(
        screen.getByRole("button", { name: MESSAGES[locale].settings.notifications[channel].test }),
      );
      await waitFor(() => expect(toast.error).toHaveBeenCalledWith(text));
    },
  );

  it("explains when the server has no SMTP", async () => {
    server.use(
      http.get(`${API}/settings/notifications`, () =>
        HttpResponse.json(ok({ ...stored, email_available: false })),
      ),
    );
    renderWithQuery(<NotificationSettings />);

    expect(await screen.findByText(/SMTP yapılandırılmamış/)).toBeInTheDocument();
  });

  it("warns and disables the test button when the profile address is unverified, leaving other channels usable", async () => {
    let putBody: unknown;
    server.use(
      http.get(`${API}/settings/notifications`, () =>
        HttpResponse.json(ok({ ...stored, email_verified: false })),
      ),
      http.put(`${API}/settings/notifications`, async ({ request }) => {
        putBody = await request.json();
        return HttpResponse.json(ok({ ...stored, email_verified: false, ...(putBody as object) }));
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<NotificationSettings />);

    expect(
      await screen.findByText(/doğrulanmadığı için bu adrese alarm gönderilmiyor/),
    ).toBeInTheDocument();
    expect(screen.getByText("ops@example.com")).toBeInTheDocument();
    expect(screen.queryByText(/adresine gönderilir/)).not.toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Hesap ayarlarından doğrulayın" })).toHaveAttribute(
      "href",
      "/account?tab=account",
    );
    expect(screen.getByRole("button", { name: "Test e-postası gönder" })).toBeDisabled();

    const pushSwitch = screen.getByRole("switch", { name: "Tarayıcı bildirimleri" });
    await user.click(pushSwitch);

    await waitFor(() =>
      expect(toast.success).toHaveBeenCalledWith("Bildirim tercihi güncellendi."),
    );
    expect(putBody).toEqual({
      email_enabled: true,
      slack_enabled: false,
      slack_webhook: null,
      webhook_enabled: false,
      webhook_url: null,
      push_enabled: true,
      mobile_enabled: false,
    });
    expect(pushSwitch).toHaveAttribute("aria-checked", "true");
  });

  it("saves the webhook URL with the other preferences", async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/settings/notifications`, () =>
        HttpResponse.json(ok({ ...stored, webhook_enabled: true })),
      ),
      http.put(`${API}/settings/notifications`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(ok({ ...stored, ...(body as object) }));
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<NotificationSettings />);

    await user.type(await screen.findByLabelText("Webhook URL"), "https://hooks.example.com/x");
    await user.click(screen.getByRole("button", { name: "Değişiklikleri kaydet" }));

    await waitFor(() =>
      expect(body).toEqual({
        email_enabled: true,
        slack_enabled: false,
        slack_webhook: null,
        webhook_enabled: true,
        webhook_url: "https://hooks.example.com/x",
        push_enabled: false,
        mobile_enabled: false,
      }),
    );
  });

  it("shows a warning on an unreadable Slack webhook and sends empty string when Remove is clicked", async () => {
    const bodies: unknown[] = [];
    server.use(
      http.get(`${API}/settings/notifications`, () =>
        HttpResponse.json(
          ok({
            ...stored,
            slack_enabled: false,
            slack_webhook: null,
            slack_webhook_unreadable: true,
            webhook_url_unreadable: true,
          }),
        ),
      ),
      http.put(`${API}/settings/notifications`, async ({ request }) => {
        const payload = (await request.json()) as Record<string, unknown>;
        bodies.push(payload);
        return HttpResponse.json(
          ok({
            ...stored,
            ...payload,
            slack_webhook: payload.slack_webhook === "" ? null : payload.slack_webhook,
            slack_webhook_unreadable: payload.slack_webhook === null,
            webhook_url_unreadable: payload.webhook_url === null,
          }),
        );
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<NotificationSettings />);

    // Both warnings are shown even while their toggles are off.
    const alerts = await screen.findAllByRole("alert");
    expect(alerts).toHaveLength(2);
    expect(alerts[0]).toHaveTextContent(/Kayıtlı adres artık okunamıyor/);

    await user.click(screen.getByRole("button", { name: "Kayıtlı Slack webhook adresini kaldır" }));

    await waitFor(() =>
      expect(bodies).toEqual([
        {
          email_enabled: true,
          slack_enabled: false,
          slack_webhook: "",
          webhook_enabled: false,
          webhook_url: null,
          push_enabled: false,
          mobile_enabled: false,
        },
      ]),
    );
    // Slack warning is cleared; generic webhook warning stays because webhook_url remained null.
    await waitFor(() => expect(screen.getAllByRole("alert")).toHaveLength(1));
    expect(toast.success).toHaveBeenCalledWith("Kayıtlı webhook adresi kaldırıldı.");
  });

  it("keeps an unreadable webhook untouched (sends null) on Save and clears it when Remove is clicked", async () => {
    const bodies: unknown[] = [];
    server.use(
      http.get(`${API}/settings/notifications`, () =>
        HttpResponse.json(
          ok({
            ...stored,
            webhook_enabled: true,
            webhook_url: null,
            webhook_url_unreadable: true,
          }),
        ),
      ),
      http.put(`${API}/settings/notifications`, async ({ request }) => {
        const payload = (await request.json()) as Record<string, unknown>;
        bodies.push(payload);
        return HttpResponse.json(
          ok({
            ...stored,
            ...payload,
            webhook_url: payload.webhook_url === "" ? null : payload.webhook_url,
            webhook_url_unreadable: payload.webhook_url === null,
          }),
        );
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<NotificationSettings />);

    expect(await screen.findByRole("alert")).toHaveTextContent(/Kayıtlı adres artık okunamıyor/);

    // Saving without touching the field sends null so the stored value is preserved.
    await user.click(screen.getByRole("button", { name: "Değişiklikleri kaydet" }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect((bodies[0] as Record<string, unknown>).webhook_url).toBeNull();
    expect(screen.getByRole("alert")).toBeInTheDocument();

    // Clicking Remove sends "" to explicitly clear the unreadable value.
    await user.click(screen.getByRole("button", { name: "Kayıtlı webhook adresini kaldır" }));
    await waitFor(() => expect(bodies).toHaveLength(2));
    expect((bodies[1] as Record<string, unknown>).webhook_url).toBe("");
    await waitFor(() => expect(screen.queryByRole("alert")).not.toBeInTheDocument());
  });

  it("does not leak an emptied or edited Slack draft when removing an unreadable generic webhook", async () => {
    const bodies: unknown[] = [];
    server.use(
      http.get(`${API}/settings/notifications`, () =>
        HttpResponse.json(
          ok({
            ...stored,
            slack_enabled: true,
            slack_webhook: "https://hooks.slack.com/services/saved",
            slack_webhook_unreadable: false,
            webhook_enabled: true,
            webhook_url: null,
            webhook_url_unreadable: true,
          }),
        ),
      ),
      http.put(`${API}/settings/notifications`, async ({ request }) => {
        const payload = (await request.json()) as Record<string, unknown>;
        bodies.push(payload);
        return HttpResponse.json(
          ok({
            ...stored,
            ...payload,
            slack_webhook:
              payload.slack_webhook === null
                ? "https://hooks.slack.com/services/saved"
                : payload.slack_webhook,
            slack_webhook_unreadable: false,
            webhook_url: payload.webhook_url === "" ? null : payload.webhook_url,
            webhook_url_unreadable: payload.webhook_url === null,
          }),
        );
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<NotificationSettings />);

    // User empties the Slack input locally (unsaved draft = ""), then clicks Remove on the generic webhook.
    const slackInput = await screen.findByLabelText("Slack webhook URL");
    await user.clear(slackInput);
    expect(slackInput).toHaveValue("");

    await user.click(screen.getByRole("button", { name: "Kayıtlı webhook adresini kaldır" }));

    // clearWebhook must send null for slack_webhook (preserving the saved URL) and the server state
    // for all non-webhook fields, never leaking the emptied "" draft.
    await waitFor(() =>
      expect(bodies).toEqual([
        {
          email_enabled: true,
          slack_enabled: true,
          slack_webhook: null,
          webhook_enabled: true,
          webhook_url: "",
          push_enabled: false,
          mobile_enabled: false,
        },
      ]),
    );
    await waitFor(() => expect(screen.queryByRole("alert")).not.toBeInTheDocument());
  });

  it("disables Remove while Save is pending and disables Save while Remove is pending", async () => {
    const pendingResolvers: Array<() => void> = [];
    server.use(
      http.get(`${API}/settings/notifications`, () =>
        HttpResponse.json(
          ok({
            ...stored,
            slack_enabled: false,
            slack_webhook: null,
            slack_webhook_unreadable: true,
            webhook_enabled: false,
            webhook_url: null,
            webhook_url_unreadable: true,
          }),
        ),
      ),
      http.put(`${API}/settings/notifications`, async ({ request }) => {
        const payload = (await request.json()) as Record<string, unknown>;
        await new Promise<void>((resolve) => {
          pendingResolvers.push(resolve);
        });
        return HttpResponse.json(
          ok({
            ...stored,
            ...payload,
            slack_webhook: payload.slack_webhook === "" ? null : payload.slack_webhook,
            slack_webhook_unreadable: payload.slack_webhook === null,
            webhook_url: payload.webhook_url === "" ? null : payload.webhook_url,
            webhook_url_unreadable: payload.webhook_url === null,
          }),
        );
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<NotificationSettings />);

    const saveButton = await screen.findByRole("button", { name: "Değişiklikleri kaydet" });
    const removeSlack = await screen.findByRole("button", {
      name: "Kayıtlı Slack webhook adresini kaldır",
    });
    const removeWebhook = screen.getByRole("button", {
      name: "Kayıtlı webhook adresini kaldır",
    });

    // 1. While Save is pending, both Remove buttons are disabled.
    await user.click(saveButton);
    await waitFor(() => expect(saveButton).toBeDisabled());
    expect(removeSlack).toBeDisabled();
    expect(removeWebhook).toBeDisabled();

    pendingResolvers.shift()?.();
    await waitFor(() => expect(removeSlack).toBeEnabled());
    expect(removeWebhook).toBeEnabled();

    // 2. While Remove is pending, Save and the other Remove button are disabled.
    await user.click(removeSlack);
    await waitFor(() => expect(removeSlack).toBeDisabled());
    expect(saveButton).toBeDisabled();
    expect(removeWebhook).toBeDisabled();

    pendingResolvers.shift()?.();
    await waitFor(() => expect(saveButton).toBeEnabled());
    expect(removeWebhook).toBeEnabled();
  });

  it("sends webhook fields as null on toggle and keeps unsaved local webhook drafts intact", async () => {
    const bodies: unknown[] = [];
    server.use(
      http.get(`${API}/settings/notifications`, () =>
        HttpResponse.json(
          ok({
            ...stored,
            slack_enabled: true,
            slack_webhook: "https://hooks.slack.com/services/saved",
            slack_webhook_unreadable: false,
            webhook_enabled: true,
            webhook_url: "https://hooks.example.com/saved",
            webhook_url_unreadable: false,
            push_enabled: false,
          }),
        ),
      ),
      http.put(`${API}/settings/notifications`, async ({ request }) => {
        const payload = (await request.json()) as Record<string, unknown>;
        bodies.push(payload);
        return HttpResponse.json(
          ok({
            ...stored,
            ...payload,
            slack_webhook:
              payload.slack_webhook === null
                ? "https://hooks.slack.com/services/saved"
                : payload.slack_webhook,
            webhook_url:
              payload.webhook_url === null
                ? "https://hooks.example.com/saved"
                : payload.webhook_url,
          }),
        );
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<NotificationSettings />);

    // Empties Slack locally and edits the generic webhook URL without clicking Save.
    const slackInput = await screen.findByLabelText("Slack webhook URL");
    const webhookInput = screen.getByLabelText("Webhook URL");
    await user.clear(slackInput);
    await user.clear(webhookInput);
    await user.type(webhookInput, "https://hooks.example.com/unsaved-draft");

    const pushSwitch = screen.getByRole("switch", { name: "Tarayıcı bildirimleri" });
    await user.click(pushSwitch);

    await waitFor(() =>
      expect(bodies).toEqual([
        {
          email_enabled: true,
          slack_enabled: true,
          slack_webhook: null,
          webhook_enabled: true,
          webhook_url: null,
          push_enabled: true,
          mobile_enabled: false,
        },
      ]),
    );
    expect(pushSwitch).toHaveAttribute("aria-checked", "true");
    // Unsaved webhook drafts stay intact in the form instead of being overwritten by server state.
    expect(slackInput).toHaveValue("");
    expect(webhookInput).toHaveValue("https://hooks.example.com/unsaved-draft");
  });

  it("rolls back only the toggled field on error while preserving unsaved webhook drafts", async () => {
    server.use(
      http.get(`${API}/settings/notifications`, () =>
        HttpResponse.json(
          ok({
            ...stored,
            webhook_enabled: true,
            webhook_url: "https://hooks.example.com/saved",
            push_enabled: false,
          }),
        ),
      ),
      http.put(`${API}/settings/notifications`, () =>
        HttpResponse.json({ success: false, message: "Server error" }, { status: 500 }),
      ),
    );
    const user = userEvent.setup();
    renderWithQuery(<NotificationSettings />);

    const webhookInput = await screen.findByLabelText("Webhook URL");
    await user.clear(webhookInput);
    await user.type(webhookInput, "https://hooks.example.com/unsaved-draft");

    const pushSwitch = screen.getByRole("switch", { name: "Tarayıcı bildirimleri" });
    await user.click(pushSwitch);

    await waitFor(() => expect(toast.error).toHaveBeenCalled());
    expect(pushSwitch).toHaveAttribute("aria-checked", "false");
    expect(webhookInput).toHaveValue("https://hooks.example.com/unsaved-draft");
  });

  it("prevents toggleOption during an in-flight Remove and prevents Remove during an in-flight toggle PUT", async () => {
    const bodies: Array<Record<string, unknown>> = [];
    const pendingResolvers: Array<() => void> = [];
    // Like the backend: null keeps the stored webhook (and its unreadable state), "" clears it.
    let serverState: Record<string, unknown> = {
      ...stored,
      slack_enabled: false,
      slack_webhook: null,
      slack_webhook_unreadable: true,
      webhook_enabled: false,
      webhook_url: null,
      webhook_url_unreadable: true,
      push_enabled: false,
    };
    server.use(
      http.get(`${API}/settings/notifications`, () => HttpResponse.json(ok(serverState))),
      http.put(`${API}/settings/notifications`, async ({ request }) => {
        const payload = (await request.json()) as Record<string, unknown>;
        bodies.push(payload);
        await new Promise<void>((resolve) => {
          pendingResolvers.push(resolve);
        });
        const next = (field: "slack_webhook" | "webhook_url") =>
          payload[field] === null
            ? { value: serverState[field], unreadable: serverState[`${field}_unreadable`] }
            : { value: payload[field] === "" ? null : payload[field], unreadable: false };
        const slack = next("slack_webhook");
        const webhook = next("webhook_url");
        serverState = {
          ...serverState,
          ...payload,
          slack_webhook: slack.value,
          slack_webhook_unreadable: slack.unreadable,
          webhook_url: webhook.value,
          webhook_url_unreadable: webhook.unreadable,
        };
        return HttpResponse.json(ok(serverState));
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<NotificationSettings />);

    const removeSlack = await screen.findByRole("button", {
      name: "Kayıtlı Slack webhook adresini kaldır",
    });
    const removeWebhook = screen.getByRole("button", {
      name: "Kayıtlı webhook adresini kaldır",
    });
    const pushSwitch = screen.getByRole("switch", { name: "Tarayıcı bildirimleri" });

    // 1. While Remove is in flight, toggling must be ignored (no PUT, switch stays unchecked).
    await user.click(removeSlack);
    await waitFor(() => expect(bodies).toHaveLength(1));
    await user.click(pushSwitch);
    expect(bodies).toHaveLength(1);
    expect(pushSwitch).toHaveAttribute("aria-checked", "false");

    pendingResolvers.shift()?.();
    await waitFor(() => expect(screen.getAllByRole("alert")).toHaveLength(1));

    // 2. While a toggle PUT is in flight, clicking Remove must be ignored (no Remove PUT).
    await user.click(pushSwitch);
    await waitFor(() => expect(bodies).toHaveLength(2));
    expect(pushSwitch).toHaveAttribute("aria-checked", "true");
    await user.click(removeWebhook);
    expect(bodies).toHaveLength(2);

    pendingResolvers.shift()?.();
    await waitFor(() =>
      expect(toast.success).toHaveBeenCalledWith("Bildirim tercihi güncellendi."),
    );

    // 3. Once the toggle PUT settles, Remove runs and reflects the updated server toggle state.
    await user.click(removeWebhook);
    await waitFor(() => expect(bodies).toHaveLength(3));
    expect(bodies[2]).toEqual({
      email_enabled: true,
      slack_enabled: false,
      slack_webhook: null,
      webhook_enabled: false,
      webhook_url: "",
      push_enabled: true,
      mobile_enabled: false,
    });

    pendingResolvers.shift()?.();
    await waitFor(() => expect(screen.queryByRole("alert")).not.toBeInTheDocument());
  });

  it("renders each channel help button in its card without changing switch names", async () => {
    server.use(http.get(`${API}/settings/notifications`, () => HttpResponse.json(ok(stored))));
    renderWithQuery(<NotificationSettings />);

    expect(await screen.findByRole("switch", { name: "E-posta" })).toHaveAccessibleName("E-posta");
    expect(screen.getByRole("switch", { name: "Slack" })).toHaveAccessibleName("Slack");
    expect(screen.getByRole("switch", { name: "Webhook" })).toHaveAccessibleName("Webhook");

    const cards = [
      ["E-posta", "notify-email"],
      ["Slack", "notify-slack"],
      ["Webhook", "notify-webhook"],
    ] as const;

    for (const [cardName, topic] of cards) {
      const card = screen.getByRole("region", { name: cardName });
      expect(
        within(card).getByRole("button", {
          name: `Yardım: ${MESSAGES.tr.help.topics[topic].title}`,
        }),
      ).toBeInTheDocument();
    }
  });
});
