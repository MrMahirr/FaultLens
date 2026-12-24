import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MESSAGES } from "@/messages";
import { act, fireEvent, screen } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { Modal } from "@/shared/components/ui/Modal";
import { registerCompanion } from "@/shared/lib/companion";
import { Severity } from "@/shared/types/common.types";
import type { LogEntryDto } from "@/features/logs/types/log.types";
import { LogDetailPanel } from "./LogDetailPanel";

const LOG: LogEntryDto = {
  id: 42,
  sourceId: 1,
  severity: Severity.ERROR,
  message: "NullPointerException at Handler.java:18",
  serviceName: "api",
  timestamp: "2026-11-09T10:00:00Z",
};

describe("LogDetailPanel", () => {
  beforeEach(() => {
    signInAs("VIEWER");
    server.use(
      http.get(`${API}/logs/:id`, () =>
        HttpResponse.json(
          ok({
            log: {
              id: LOG.id,
              source_id: LOG.sourceId,
              severity: LOG.severity,
              message: LOG.message,
              service_name: LOG.serviceName,
              timestamp: LOG.timestamp,
            },
            analyses: [],
          }),
        ),
      ),
    );
  });

  it("renders the dialog in document.body outside the page container", () => {
    const { container } = renderWithQuery(<LogDetailPanel log={LOG} onClose={vi.fn()} />);

    const dialog = screen.getByRole("dialog", { name: MESSAGES.tr.logs.detail.title });
    expect(document.body).toContainElement(dialog);
    expect(container).not.toContainElement(dialog);
  });

  it("calls onClose when the close button is clicked", () => {
    const onClose = vi.fn();
    renderWithQuery(<LogDetailPanel log={LOG} onClose={onClose} />);

    fireEvent.click(screen.getByRole("button", { name: MESSAGES.tr.logs.detail.close }));
    expect(onClose).toHaveBeenCalledOnce();
  });

  it("closes on Escape when no modal is above it", () => {
    const onClose = vi.fn();
    renderWithQuery(<LogDetailPanel log={LOG} onClose={onClose} />);

    fireEvent.keyDown(document, { key: "Escape" });
    expect(onClose).toHaveBeenCalledOnce();
  });

  it("leaves Escape to a Modal open above it, then closes on the next Escape", () => {
    const onPanelClose = vi.fn();
    const onModalClose = vi.fn();
    const { rerender } = renderWithQuery(
      <>
        <LogDetailPanel log={LOG} onClose={onPanelClose} />
      </>,
    );

    expect(screen.getByText(LOG.message)).toBeInTheDocument();

    // Mount the Modal after the panel is already open so its layer sits on top and its
    // document keydown listener is registered after the panel's.
    rerender(
      <>
        <LogDetailPanel log={LOG} onClose={onPanelClose} />
        <Modal isOpen onClose={onModalClose} title="Üst pencere">
          içerik
        </Modal>
      </>,
    );
    expect(screen.getByRole("dialog", { name: "Üst pencere" })).toBeInTheDocument();

    fireEvent.keyDown(document, { key: "Escape" });
    expect(onModalClose).toHaveBeenCalledOnce();
    expect(onPanelClose).not.toHaveBeenCalled();

    rerender(
      <>
        <LogDetailPanel log={LOG} onClose={onPanelClose} />
      </>,
    );

    fireEvent.keyDown(document, { key: "Escape" });
    expect(onPanelClose).toHaveBeenCalledOnce();
  });

  it("adds log-drawer and sets aria-owns only while topmost with a companion", () => {
    const companion = document.createElement("div");
    companion.id = "help-panel-log";
    document.body.appendChild(companion);

    try {
      const { rerender } = renderWithQuery(<LogDetailPanel log={LOG} onClose={vi.fn()} />);

      const drawer = screen.getByRole("dialog", { name: MESSAGES.tr.logs.detail.title });
      expect(drawer.parentElement).toHaveClass("log-drawer");
      expect(drawer).not.toHaveAttribute("aria-owns");

      let unregister: (() => void) | undefined;
      act(() => {
        unregister = registerCompanion(companion);
      });
      expect(drawer).toHaveAttribute("aria-owns", "help-panel-log");

      // A Modal opened above the drawer takes over aria-owns.
      rerender(
        <>
          <LogDetailPanel log={LOG} onClose={vi.fn()} />
          <Modal isOpen onClose={vi.fn()} title="Üst pencere">
            içerik
          </Modal>
        </>,
      );
      const modal = screen.getByRole("dialog", { name: "Üst pencere" });
      expect(modal).toHaveAttribute("aria-owns", "help-panel-log");
      expect(drawer).not.toHaveAttribute("aria-owns");

      // Closing the Modal returns aria-owns to the drawer.
      rerender(<LogDetailPanel log={LOG} onClose={vi.fn()} />);
      expect(drawer).toHaveAttribute("aria-owns", "help-panel-log");

      act(() => {
        unregister?.();
      });
      expect(drawer).not.toHaveAttribute("aria-owns");
    } finally {
      companion.remove();
    }
  });
});
