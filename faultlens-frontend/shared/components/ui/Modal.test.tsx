import { act, render, screen, waitFor, within } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { useCallback, useState } from "react";
import { describe, expect, it, vi } from "vitest";
import { registerCompanion } from "@/shared/lib/companion";
import { ConfirmDialog } from "./ConfirmDialog";
import { Modal } from "./Modal";

function Harness() {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button onClick={() => setOpen(true)}>Aç</button>
      <Modal isOpen={open} onClose={() => setOpen(false)} title="Başlık">
        <input aria-label="Birinci" />
        <input aria-label="İkinci" />
      </Modal>
    </>
  );
}

describe("Modal", () => {
  it("describes the dialog by its description and by further content named with describedBy", () => {
    render(
      <Modal
        isOpen
        onClose={() => {}}
        title="Başlık"
        description="Kısa açıklama"
        describedBy="extra"
      >
        <p id="extra">Ayrıntılar</p>
      </Modal>,
    );

    const dialog = screen.getByRole("dialog", { name: "Başlık" });
    expect(dialog).toHaveAccessibleDescription("Kısa açıklama Ayrıntılar");
  });

  it("traps Tab inside the dialog and returns focus to the trigger on Esc", async () => {
    const user = userEvent.setup();
    render(<Harness />);
    const trigger = screen.getByRole("button", { name: "Aç" });

    await user.click(trigger);
    const dialog = screen.getByRole("dialog", { name: "Başlık" });
    const close = within(dialog).getByRole("button", { name: "Kapat" });
    expect(close).toHaveFocus(); // first focusable

    await user.tab();
    expect(within(dialog).getByLabelText("Birinci")).toHaveFocus();
    await user.tab();
    expect(within(dialog).getByLabelText("İkinci")).toHaveFocus();
    await user.tab(); // wraps
    expect(close).toHaveFocus();
    await user.tab({ shift: true }); // wraps backwards
    expect(within(dialog).getByLabelText("İkinci")).toHaveFocus();

    await user.keyboard("{Escape}");
    expect(trigger).toHaveFocus();
    // Removed after the exit animation.
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  });

  it("Escape closes only the topmost of two open modals", async () => {
    const user = userEvent.setup();
    const outer = vi.fn();
    const inner = vi.fn();
    render(
      <>
        <Modal isOpen onClose={outer} title="A">
          a
        </Modal>
        <Modal isOpen onClose={inner} title="B">
          b
        </Modal>
      </>,
    );

    await user.keyboard("{Escape}");
    expect(inner).toHaveBeenCalledOnce();
    expect(outer).not.toHaveBeenCalled();
  });

  it("keeps the order when the outer modal re-renders with a new onClose", async () => {
    const user = userEvent.setup();
    const outer1 = vi.fn();
    const outer2 = vi.fn();
    const inner = vi.fn();
    const { rerender } = render(
      <>
        <Modal isOpen onClose={outer1} title="A">
          a
        </Modal>
        <Modal isOpen onClose={inner} title="B">
          b
        </Modal>
      </>,
    );

    // Re-rendering the outer modal with a new onClose re-registers its document listener after
    // the inner modal's; the inner modal must remain topmost and handle Escape alone.
    rerender(
      <>
        <Modal isOpen onClose={outer2} title="A">
          a
        </Modal>
        <Modal isOpen onClose={inner} title="B">
          b
        </Modal>
      </>,
    );

    await user.keyboard("{Escape}");
    expect(inner).toHaveBeenCalledOnce();
    expect(outer1).not.toHaveBeenCalled();
    expect(outer2).not.toHaveBeenCalled();
  });

  it("closes two stacked dialogs one at a time across two Escape presses", async () => {
    const user = userEvent.setup();
    const onOuterClose = vi.fn();

    function NestedHarness({ tick }: { tick: number }) {
      const [outerOpen, setOuterOpen] = useState(true);
      const [innerOpen, setInnerOpen] = useState(true);
      const closeInner = useCallback(() => setInnerOpen(false), []);
      return (
        <>
          <Modal
            isOpen={outerOpen}
            onClose={() => {
              onOuterClose(tick);
              setOuterOpen(false);
            }}
            title="A"
          >
            a
          </Modal>
          <Modal isOpen={innerOpen} onClose={closeInner} title="B">
            b
          </Modal>
        </>
      );
    }

    const { rerender } = render(<NestedHarness tick={0} />);
    // Outer's fresh onClose re-registers its Escape listener after inner's.
    rerender(<NestedHarness tick={1} />);

    await user.keyboard("{Escape}");
    expect(onOuterClose).not.toHaveBeenCalled();
    await waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "B" })).not.toBeInTheDocument();
    });
    expect(screen.getByRole("dialog", { name: "A" })).toBeInTheDocument();

    await user.keyboard("{Escape}");
    expect(onOuterClose).toHaveBeenCalledOnce();
    await waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "A" })).not.toBeInTheDocument();
    });
  });

  it("ignores Escape when another handler already prevented default", () => {
    const onClose = vi.fn();
    render(
      <Modal isOpen onClose={onClose} title="Başlık">
        içerik
      </Modal>,
    );

    const event = new KeyboardEvent("keydown", { key: "Escape", cancelable: true });
    event.preventDefault();
    expect(event.defaultPrevented).toBe(true);
    act(() => {
      document.dispatchEvent(event);
    });

    expect(onClose).not.toHaveBeenCalled();
  });

  it("Tab stays inside the topmost modal", async () => {
    const user = userEvent.setup();
    render(
      <>
        <Modal isOpen onClose={() => {}} title="A">
          <input aria-label="A alanı" />
        </Modal>
        <Modal isOpen onClose={() => {}} title="B">
          <input aria-label="B alanı" />
        </Modal>
      </>,
    );

    const dialogB = screen.getByRole("dialog", { name: "B" });
    const closeB = within(dialogB).getByRole("button", { name: "Kapat" });
    const inputB = within(dialogB).getByLabelText("B alanı");

    expect(closeB).toHaveFocus();
    await user.tab();
    expect(inputB).toHaveFocus();
    await user.tab();
    expect(closeB).toHaveFocus();
    await user.tab({ shift: true });
    expect(inputB).toHaveFocus();
  });

  it("does not put initial focus on an element marked data-autofocus-skip", async () => {
    const user = userEvent.setup();
    render(
      <Modal
        isOpen
        onClose={() => {}}
        title="Başlık"
        help={
          <button type="button" data-autofocus-skip="">
            Yardım
          </button>
        }
      >
        <input aria-label="Alan" />
      </Modal>,
    );

    const dialog = screen.getByRole("dialog", { name: "Başlık" });
    const heading = within(dialog).getByRole("heading", { level: 2, name: "Başlık" });
    const helpButton = within(dialog).getByRole("button", { name: "Yardım" });
    const closeButton = within(dialog).getByRole("button", { name: "Kapat" });
    const input = within(dialog).getByLabelText("Alan");

    // Help sits beside the heading, not inside it, and is skipped for default initial focus.
    expect(heading).not.toContainElement(helpButton);
    expect(closeButton).toHaveFocus();

    // Tab cycling still reaches the skipped element.
    await user.tab();
    expect(input).toHaveFocus();
    await user.tab();
    expect(helpButton).toHaveFocus();
    await user.tab();
    expect(closeButton).toHaveFocus();
  });

  it("falls back to a data-autofocus-skip element when nothing else is focusable", () => {
    render(
      <Modal
        isOpen
        onClose={() => {}}
        title="Başlık"
        showCloseButton={false}
        help={
          <button type="button" data-autofocus-skip="">
            Yardım
          </button>
        }
      >
        <p>Salt metin</p>
      </Modal>,
    );

    expect(screen.getByRole("button", { name: "Yardım" })).toHaveFocus();
  });

  it("sets aria-owns reactively on the topmost open modal while a companion is registered", () => {
    const companion = document.createElement("div");
    companion.id = "help-panel-test";
    document.body.appendChild(companion);

    try {
      const { rerender } = render(
        <Modal isOpen onClose={() => {}} title="Dış">
          dış
        </Modal>,
      );

      const outer = screen.getByRole("dialog", { name: "Dış" });
      expect(outer).not.toHaveAttribute("aria-owns");

      let unregister: (() => void) | undefined;
      act(() => {
        unregister = registerCompanion(companion);
      });
      expect(outer).toHaveAttribute("aria-owns", "help-panel-test");

      // Opening a second modal moves aria-owns to the topmost one only.
      rerender(
        <>
          <Modal isOpen onClose={() => {}} title="Dış">
            dış
          </Modal>
          <Modal isOpen onClose={() => {}} title="İç">
            iç
          </Modal>
        </>,
      );

      const inner = screen.getByRole("dialog", { name: "İç" });
      expect(inner).toHaveAttribute("aria-owns", "help-panel-test");
      expect(outer).not.toHaveAttribute("aria-owns");

      // Closing the inner modal returns aria-owns to the outer one.
      rerender(
        <>
          <Modal isOpen onClose={() => {}} title="Dış">
            dış
          </Modal>
          <Modal isOpen={false} onClose={() => {}} title="İç">
            iç
          </Modal>
        </>,
      );
      expect(outer).toHaveAttribute("aria-owns", "help-panel-test");

      act(() => {
        unregister?.();
      });
      expect(outer).not.toHaveAttribute("aria-owns");
    } finally {
      companion.remove();
    }
  });
});

describe("Modal focus return", () => {
  function AutoFocusHarness({ nested = false }: { nested?: boolean }) {
    const [open, setOpen] = useState(false);
    const [innerOpen, setInnerOpen] = useState(false);
    return (
      <>
        <button onClick={() => setOpen(true)}>Aç</button>
        <Modal isOpen={open} onClose={() => setOpen(false)} title="Başlık">
          {/* autoFocus takes focus while the dialog mounts, before any effect could note the opener. */}
          <input aria-label="Alan" autoFocus />
          {nested && <button onClick={() => setInnerOpen(true)}>İç aç</button>}
        </Modal>
        <Modal isOpen={innerOpen} onClose={() => setInnerOpen(false)} title="İç">
          <input aria-label="İç alan" autoFocus />
        </Modal>
      </>
    );
  }

  it("returns focus to the trigger when a field inside took focus on its own (autoFocus)", async () => {
    const user = userEvent.setup();
    render(<AutoFocusHarness />);
    const trigger = screen.getByRole("button", { name: "Aç" });

    await user.click(trigger);
    expect(screen.getByLabelText("Alan")).toHaveFocus();

    await user.keyboard("{Escape}");
    expect(trigger).toHaveFocus();
  });

  it("returns focus to the opener of each dialog when one dialog opens from another", async () => {
    const user = userEvent.setup();
    render(<AutoFocusHarness nested />);

    await user.click(screen.getByRole("button", { name: "Aç" }));
    const innerTrigger = screen.getByRole("button", { name: "İç aç" });
    await user.click(innerTrigger);
    expect(screen.getByLabelText("İç alan")).toHaveFocus();

    await user.click(
      within(screen.getByRole("dialog", { name: "İç" })).getByRole("button", { name: "Kapat" }),
    );
    expect(innerTrigger).toHaveFocus();
  });
});

describe("ConfirmDialog", () => {
  it("is an alertdialog with the focus on Cancel; confirm runs the action and closes", async () => {
    const user = userEvent.setup();
    const onConfirm = vi.fn().mockResolvedValue(undefined);
    const onClose = vi.fn();
    render(
      <ConfirmDialog
        isOpen
        onClose={onClose}
        onConfirm={onConfirm}
        title="Silinsin mi?"
        description="Geri alınamaz."
      />,
    );

    const dialog = screen.getByRole("alertdialog", { name: "Silinsin mi?" });
    expect(within(dialog).getByRole("button", { name: "Vazgeç" })).toHaveFocus();

    await user.click(within(dialog).getByRole("button", { name: "Sil" }));
    expect(onConfirm).toHaveBeenCalledOnce();
    expect(onClose).toHaveBeenCalledOnce();
  });

  it("stays open when the action fails", async () => {
    const user = userEvent.setup();
    const onClose = vi.fn();
    render(
      <ConfirmDialog
        isOpen
        onClose={onClose}
        onConfirm={() => Promise.reject(new Error("nope"))}
        title="Silinsin mi?"
      />,
    );

    await user.click(screen.getByRole("button", { name: "Sil" }));
    expect(onClose).not.toHaveBeenCalled();
  });
});
