import { screen } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderWithQuery, signInAs } from "@/test/utils";
import type { LogSourceDto } from "../types/source.types";
import { SourceCard } from "./SourceCard";

vi.mock("../hooks/useHostSourcePolicy", () => ({
  useHostSourcePolicy: () => ({ allowHostSources: true }),
}));

const ssh = {
  id: 3,
  name: "edge-ssh",
  type: "SSH",
  config: "{}",
  enabled: true,
  status: "WARNING", // what the API says of an enabled source that does not run
  health: "ERROR",
  lastError: "QUOTA_EXCEEDED: daily log line quota used up",
  lastErrorAt: new Date().toISOString(),
} as unknown as LogSourceDto;

beforeEach(() => signInAs("ADMIN"));

describe("a source the daily quota stopped", () => {
  it("says so in our words, with no raw error text and no test button", () => {
    renderWithQuery(<SourceCard source={ssh} index={0} />);

    expect(screen.getByTestId("source-quota-paused")).toHaveTextContent("00:00 UTC");
    expect(screen.getByTestId("source-quota-paused")).toHaveTextContent("kendiliğinden devam eder");
    expect(screen.queryByTestId("source-last-error")).not.toBeInTheDocument();
    expect(screen.queryByText(/QUOTA_EXCEEDED/)).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Test" })).not.toBeInTheDocument();
  });

  it("still lets an editor disable or delete it", async () => {
    renderWithQuery(<SourceCard source={ssh} index={0} />);

    await userEvent.setup().click(screen.getByRole("button", { name: "Kaynak işlemleri" }));
    expect(screen.getByRole("menuitem", { name: "Devre Dışı Bırak" })).toBeInTheDocument();
    expect(screen.getByRole("menuitem", { name: "Sil" })).toBeInTheDocument();
  });

  it("shows nothing about the quota once the source is healthy again", () => {
    renderWithQuery(
      <SourceCard
        source={{ ...ssh, status: "CONNECTED", health: "CONNECTED" } as LogSourceDto}
        index={0}
      />,
    );

    expect(screen.queryByTestId("source-quota-paused")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Test" })).toBeInTheDocument();
  });
});
