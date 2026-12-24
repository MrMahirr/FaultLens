import { screen, waitFor } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { IngestSetup } from "./IngestSetup";

const TOKEN = "flk_Zz99Yy88_0123456789abcdefghijABCDEFGHIJkl";

beforeEach(() => {
  vi.spyOn(toast, "error").mockImplementation(() => "");
});

describe("IngestSetup", () => {
  it("lets an admin create a key bound to the source and shows it in the snippets", async () => {
    signInAs("ADMIN");
    let body: unknown;
    server.use(
      http.post(`${API}/api-keys`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(
          ok({ key: { id: 1, name: "orders-http-ingest", scopes: ["logs:ingest"] }, token: TOKEN }),
          { status: 201 },
        );
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<IngestSetup sourceId={7} sourceName="orders-http" />);

    // Before a key exists the snippets reference the environment variable.
    expect(screen.getByLabelText("JSON (curl)")).toHaveTextContent("$FAULTLENS_API_KEY");
    const otelSnippet = screen.getByLabelText("OpenTelemetry Collector");
    expect(otelSnippet).toHaveTextContent("otlphttp/faultlens");
    expect(otelSnippet).toHaveTextContent("send_batch_size: 5000");
    expect(otelSnippet).toHaveTextContent("send_batch_max_size: 5000");
    expect(otelSnippet).toHaveTextContent("processors: [batch]");

    await user.click(screen.getByRole("button", { name: "Ingest anahtarı oluştur" }));

    await waitFor(() =>
      expect(body).toEqual({
        name: "orders-http-ingest",
        scopes: ["logs:ingest"],
        source_id: 7,
        expires_in_days: 365,
      }),
    );
    expect(await screen.findByLabelText("API key")).toHaveTextContent(TOKEN);
    expect(screen.getByLabelText("JSON (curl)")).toHaveTextContent(TOKEN);
  });

  it("omits a fixed timestamp from the curl example and renders valid JSON", () => {
    signInAs("ADMIN");
    renderWithQuery(<IngestSetup sourceId={7} sourceName="orders-http" />);

    const curl = screen.getByLabelText("JSON (curl)").textContent ?? "";
    expect(curl).not.toContain("timestamp");

    // Extract the single-quoted -d payload and confirm it parses as a log array.
    const payload = curl.match(/-d '([^']+)'/)?.[1];
    expect(payload).toBeDefined();
    const records = JSON.parse(payload ?? "") as Array<Record<string, unknown>>;
    expect(records).toHaveLength(1);
    expect(records[0]).toMatchObject({
      severity: "ERROR",
      message: "Payment failed",
      service_name: "orders",
    });
    expect(records[0]).not.toHaveProperty("timestamp");
  });

  it("tells editors that an admin has to create the key", () => {
    signInAs("EDITOR");
    renderWithQuery(<IngestSetup sourceId={7} sourceName="orders-http" />);

    expect(
      screen.queryByRole("button", { name: "Ingest anahtarı oluştur" }),
    ).not.toBeInTheDocument();
    expect(screen.getByText(/Anahtarı bir yönetici oluşturmalı/)).toBeInTheDocument();
  });
});
