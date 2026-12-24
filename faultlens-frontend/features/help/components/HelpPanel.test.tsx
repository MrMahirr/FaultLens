import { http, HttpResponse } from "msw";
import { NextIntlClientProvider } from "next-intl";
import userEvent from "@testing-library/user-event";
import { useLayoutEffect, useState } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CreateRuleModal } from "@/features/alarms/components/CreateRuleModal";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { MESSAGES, type Messages } from "@/messages";
import { Dropdown } from "@/shared/components/ui/Dropdown";
import { Modal } from "@/shared/components/ui/Modal";
import { DESKTOP_QUERY } from "@/shared/hooks/useMediaQuery";
import { DEFAULT_THEME, type ThemeId } from "@/shared/lib/theme";
import { useUIStore } from "@/shared/store/ui.store";
import { API, ok, server } from "@/test/msw/server";
import { act, fireEvent, render, screen, waitFor, within } from "@/test/rtl";
import { renderInProject, renderWithQuery, signInAs } from "@/test/utils";
import { HELP_TOPICS } from "../lib/topics";
import type {
  HelpMediaEntry,
  HelpMediaManifest,
  HelpTopic,
  HelpTopicId,
} from "../types/help.types";
import { HelpButton } from "./HelpButton";
import { HelpPanel } from "./HelpPanel";

const mockManifest = vi.hoisted(() => ({}) as HelpMediaManifest);

vi.mock("../lib/media.manifest.json", () => ({
  default: mockManifest,
}));

vi.mock("../lib/topics", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../lib/topics")>();
  return {
    ...actual,
    // No related topics unless a test adds one, whatever the real registry links to.
    HELP_TOPICS: {
      ...actual.HELP_TOPICS,
      "alarm-rule": { ...actual.HELP_TOPICS["alarm-rule"], related: [] },
    },
  };
});

const ALARM_RULE_TEXT = MESSAGES.tr.help.topics["alarm-rule"];
const ORIGINAL_ALARM_RULE: HelpTopic = { ...HELP_TOPICS["alarm-rule"] };
const topicRegistry = HELP_TOPICS as Record<string, HelpTopic>;
const RELATED_TOPIC_ID = "related-topic" as HelpTopicId;

const originalMatchMedia = window.matchMedia;

function mockDesktopMedia(initialDesktop: boolean) {
  let matches = initialDesktop;
  const listeners = new Set<(event: MediaQueryListEvent) => void>();

  window.matchMedia = vi.fn().mockImplementation((query: string) => ({
    matches: query === DESKTOP_QUERY ? matches : false,
    media: query,
    addEventListener: (_type: string, listener: (event: MediaQueryListEvent) => void) => {
      if (query === DESKTOP_QUERY) listeners.add(listener);
    },
    removeEventListener: (_type: string, listener: (event: MediaQueryListEvent) => void) => {
      if (query === DESKTOP_QUERY) listeners.delete(listener);
    },
  }));

  return {
    setDesktop(next: boolean) {
      matches = next;
      const event = { matches: next, media: DESKTOP_QUERY } as MediaQueryListEvent;
      for (const listener of listeners) {
        listener(event);
      }
    },
  };
}

function HostDialog({ isOpen = true }: { isOpen?: boolean }) {
  const [closed, setClosed] = useState(false);
  return (
    <Modal
      isOpen={isOpen && !closed}
      onClose={() => setClosed(true)}
      title="Ev sahibi pencere"
      help={<HelpButton topic="alarm-rule" />}
    >
      <p>İçerik</p>
    </Modal>
  );
}

describe("HelpPanel", () => {
  beforeEach(() => {
    mockDesktopMedia(true);
    signInAs("EDITOR");
  });

  afterEach(() => {
    topicRegistry["alarm-rule"] = ORIGINAL_ALARM_RULE;
    delete topicRegistry[RELATED_TOPIC_ID];
    window.matchMedia = originalMatchMedia;
    document.body.style.overflow = "";
    delete document.documentElement.dataset.motion;
    sessionStorage.clear();
    useAuthStore.setState({ token: null, user: null });
  });

  it("stays non-modal on desktop and closes on Escape only when focus is inside", async () => {
    const user = userEvent.setup();
    const onPageAction = vi.fn();

    const { container } = render(
      <div>
        <button type="button" onClick={onPageAction}>
          Sayfa düğmesi
        </button>
        <HelpButton topic="alarm-rule" />
      </div>,
    );

    const helpButton = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });
    await user.click(helpButton);

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    expect(dialog).not.toHaveAttribute("aria-modal");
    expect(document.body).toContainElement(dialog);
    expect(container).not.toContainElement(dialog);
    expect(dialog.parentElement).toHaveClass("z-[65]");
    expect(dialog.parentElement).not.toHaveClass("z-50");
    expect(document.body.style.overflow).not.toBe("hidden");

    // Focus moved inside the panel on open.
    expect(dialog.contains(document.activeElement)).toBe(true);

    // Page buttons still work while the non-modal panel is open.
    const pageButton = screen.getByRole("button", { name: "Sayfa düğmesi" });
    await user.click(pageButton);
    expect(onPageAction).toHaveBeenCalledOnce();
    expect(pageButton).toHaveFocus();

    // Escape while focus is outside the panel does not close or preventDefault.
    const outsideEsc = new KeyboardEvent("keydown", {
      key: "Escape",
      bubbles: true,
      cancelable: true,
    });
    act(() => {
      pageButton.dispatchEvent(outsideEsc);
    });
    expect(outsideEsc.defaultPrevented).toBe(false);
    expect(screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title })).toBeInTheDocument();

    // Escape while focus is inside the panel closes it, prevents default, and returns focus.
    const closeButton = within(dialog).getByRole("button", { name: MESSAGES.tr.help.ui.close });
    closeButton.focus();
    const insideEsc = new KeyboardEvent("keydown", {
      key: "Escape",
      bubbles: true,
      cancelable: true,
    });
    act(() => {
      closeButton.dispatchEvent(insideEsc);
    });
    expect(insideEsc.defaultPrevented).toBe(true);
    expect(screen.queryByRole("dialog", { name: ALARM_RULE_TEXT.title })).not.toBeInTheDocument();
    expect(helpButton).toHaveFocus();
  });

  it("keeps focus on the page when a non-modal panel closes with focus outside", async () => {
    const user = userEvent.setup();

    function ControlledHarness() {
      const [open, setOpen] = useState(false);
      return (
        <div>
          <button type="button" onClick={() => setOpen(true)}>
            Yardımı aç
          </button>
          <button type="button" onClick={() => setOpen(false)}>
            Dışarıdan kapat
          </button>
          {open && <HelpPanel topic="alarm-rule" onClose={() => setOpen(false)} modal={false} />}
        </div>
      );
    }

    render(<ControlledHarness />);
    const openBtn = screen.getByRole("button", { name: "Yardımı aç" });
    const outsideCloseBtn = screen.getByRole("button", { name: "Dışarıdan kapat" });

    await user.click(openBtn);
    expect(screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title })).toBeInTheDocument();

    await user.click(outsideCloseBtn);
    expect(screen.queryByRole("dialog", { name: ALARM_RULE_TEXT.title })).not.toBeInTheDocument();
    expect(outsideCloseBtn).toHaveFocus();
  });

  it("opens docked beside CreateRuleModal on desktop and keeps input on Escape", async () => {
    const user = userEvent.setup();
    const onModalClose = vi.fn();
    server.use(http.get(`${API}/sources`, () => HttpResponse.json(ok([]))));

    renderWithQuery(<CreateRuleModal isOpen onClose={onModalClose} />);

    const modalDialog = screen.getByRole("dialog", { name: MESSAGES.tr.alarms.form.title });
    const nameInput = within(modalDialog).getByLabelText(MESSAGES.tr.alarms.form.name);
    await user.type(nameInput, "abc");
    expect(nameInput).toHaveValue("abc");

    const helpButton = within(modalDialog).getByRole("button", {
      name: "Yardım: Alarm kuralı oluşturma",
    });
    await user.click(helpButton);

    const helpDialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    expect(helpDialog).not.toHaveAttribute("aria-modal");
    expect(helpDialog.parentElement).toHaveClass("z-[65]");
    expect(modalDialog).toHaveAttribute("aria-owns", helpDialog.id);
    expect(document.body.style.overflow).toBe("hidden");

    // Clicking inside the docked panel must not close CreateRuleModal.
    const problemButton = within(helpDialog).getByRole("button", {
      name: ALARM_RULE_TEXT.problems["no-alarm"].question,
    });
    await user.click(problemButton);
    expect(onModalClose).not.toHaveBeenCalled();

    // First Escape closes only the help panel; CreateRuleModal stays open with "abc".
    await user.keyboard("{Escape}");
    expect(screen.queryByRole("dialog", { name: ALARM_RULE_TEXT.title })).not.toBeInTheDocument();
    expect(onModalClose).not.toHaveBeenCalled();
    expect(modalDialog).not.toHaveAttribute("aria-owns");
    expect(screen.getByRole("dialog", { name: MESSAGES.tr.alarms.form.title })).toBeInTheDocument();
    expect(nameInput).toHaveValue("abc");
    expect(helpButton).toHaveFocus();

    // Second Escape now closes CreateRuleModal.
    await user.keyboard("{Escape}");
    expect(onModalClose).toHaveBeenCalledOnce();
  });

  it("opens modal over CreateRuleModal below 1024 px and keeps input on Escape", async () => {
    const user = userEvent.setup();
    const onModalClose = vi.fn();
    mockDesktopMedia(false);
    server.use(http.get(`${API}/sources`, () => HttpResponse.json(ok([]))));

    renderWithQuery(<CreateRuleModal isOpen onClose={onModalClose} />);

    const modalDialog = screen.getByRole("dialog", { name: MESSAGES.tr.alarms.form.title });
    const nameInput = within(modalDialog).getByLabelText(MESSAGES.tr.alarms.form.name);
    await user.type(nameInput, "abc");

    const helpButton = within(modalDialog).getByRole("button", {
      name: "Yardım: Alarm kuralı oluşturma",
    });
    await user.click(helpButton);

    const helpDialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    expect(helpDialog).toHaveAttribute("aria-modal", "true");
    expect(helpDialog.parentElement?.className).toContain("z-[65]");
    expect(modalDialog).not.toHaveAttribute("aria-owns");
    expect(document.documentElement.hasAttribute("data-help-docked")).toBe(false);

    await user.keyboard("{Escape}");
    expect(screen.queryByRole("dialog", { name: ALARM_RULE_TEXT.title })).not.toBeInTheDocument();
    expect(onModalClose).not.toHaveBeenCalled();
    expect(nameInput).toHaveValue("abc");
    expect(helpButton).toHaveFocus();

    await user.keyboard("{Escape}");
    expect(onModalClose).toHaveBeenCalledOnce();
  });

  it("follows DESKTOP_QUERY viewport changes while open", async () => {
    const user = userEvent.setup();
    const viewport = mockDesktopMedia(true);

    render(<HelpButton topic="alarm-rule" />);
    const helpButton = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    await user.click(helpButton);
    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    expect(dialog).not.toHaveAttribute("aria-modal");
    expect(document.body.style.overflow).not.toBe("hidden");

    act(() => {
      viewport.setDesktop(false);
    });
    expect(dialog).toHaveAttribute("aria-modal", "true");
    expect(dialog.parentElement?.className).toContain("z-[65]");
    expect(document.body.style.overflow).toBe("hidden");

    // Tab stays trapped inside the modal panel.
    const closeBtn = within(dialog).getByRole("button", { name: MESSAGES.tr.help.ui.close });
    const problemBtn = within(dialog).getByRole("button", {
      name: ALARM_RULE_TEXT.problems["no-alarm"].question,
    });
    closeBtn.focus();
    await user.tab();
    expect(problemBtn).toHaveFocus();
    await user.tab();
    expect(closeBtn).toHaveFocus();

    act(() => {
      viewport.setDesktop(true);
    });
    expect(dialog).not.toHaveAttribute("aria-modal");
    expect(dialog.parentElement).toHaveClass("z-[65]");
    expect(dialog.parentElement).not.toHaveClass("z-50");
    expect(document.body.style.overflow).toBe("");

    await user.click(closeBtn);
    expect(screen.queryByRole("dialog", { name: ALARM_RULE_TEXT.title })).not.toBeInTheDocument();
    expect(helpButton).toHaveFocus();
  });

  it("returns focus to the help button when closing a modal panel via scrim", async () => {
    const user = userEvent.setup();
    mockDesktopMedia(false);

    render(<HelpButton topic="alarm-rule" />);
    const helpButton = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    await user.click(helpButton);
    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    expect(dialog).toHaveAttribute("aria-modal", "true");

    const scrim = dialog.previousElementSibling as HTMLElement;
    expect(scrim).toHaveAttribute("aria-hidden", "true");
    await user.click(scrim);

    expect(screen.queryByRole("dialog", { name: ALARM_RULE_TEXT.title })).not.toBeInTheDocument();
    expect(helpButton).toHaveFocus();
  });

  it("shows the role notice only for a project VIEWER", async () => {
    // Outside a project (e.g. account/workspace screens), no role notice is shown even for VIEWER.
    signInAs("VIEWER");
    const { unmount: unmountOutside } = render(
      <HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />,
    );
    expect(screen.queryByRole("note")).not.toBeInTheDocument();
    unmountOutside();

    // Inside a project where the member is VIEWER, the role notice is shown.
    const { unmount: unmountViewer } = renderInProject(
      <HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />,
      "VIEWER",
    );
    await screen.findByRole("dialog", { name: ALARM_RULE_TEXT.title });
    expect(screen.getByRole("note")).toHaveTextContent(MESSAGES.tr.help.ui.roleNotice.edit);
    unmountViewer();

    // Topics without `requires` do not render a role notice even for a project VIEWER.
    topicRegistry["alarm-rule"] = { ...ORIGINAL_ALARM_RULE, requires: undefined };
    const { unmount: unmountUnrestricted } = renderInProject(
      <HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />,
      "VIEWER",
    );
    await screen.findByRole("dialog", { name: ALARM_RULE_TEXT.title });
    expect(screen.queryByRole("note")).not.toBeInTheDocument();
    unmountUnrestricted();

    // Inside a project where the member is EDITOR, no notice is shown (even with a VIEWER token).
    topicRegistry["alarm-rule"] = ORIGINAL_ALARM_RULE;
    renderInProject(<HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />, "EDITOR");
    await screen.findByRole("dialog", { name: ALARM_RULE_TEXT.title });
    expect(screen.queryByRole("note")).not.toBeInTheDocument();
  });

  it("scrolls to top on topic prop change without moving focus", () => {
    const onClose = vi.fn();
    const triageTitle = MESSAGES.tr.help.topics["alarm-triage"].title;
    const { rerender } = render(
      <div>
        <button type="button">Sekme</button>
        <HelpPanel topic="alarm-triage" onClose={onClose} modal={false} />
      </div>,
    );

    const tabButton = screen.getByRole("button", { name: "Sekme" });
    tabButton.focus();
    const dialog = screen.getByRole("dialog", { name: triageTitle });
    dialog.scrollTop = 240;

    // Re-rendering the same topic preserves the current scroll position.
    rerender(
      <div>
        <button type="button">Sekme</button>
        <HelpPanel topic="alarm-triage" onClose={onClose} modal={false} />
      </div>,
    );
    expect(dialog.scrollTop).toBe(240);
    expect(tabButton).toHaveFocus();

    // Changing the topic prop resets scroll to the top without stealing focus.
    rerender(
      <div>
        <button type="button">Sekme</button>
        <HelpPanel topic="alarm-rule" onClose={onClose} modal={false} />
      </div>,
    );
    expect(screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title })).toBe(dialog);
    expect(dialog.scrollTop).toBe(0);
    expect(tabButton).toHaveFocus();
  });

  it("omits empty related section and navigates related topics in place", async () => {
    const user = userEvent.setup();
    const onClose = vi.fn();

    // No related topics: section is omitted.
    const { unmount } = render(<HelpPanel topic="alarm-rule" onClose={onClose} modal={false} />);
    expect(
      screen.queryByRole("heading", { level: 3, name: MESSAGES.tr.help.ui.relatedHeading }),
    ).not.toBeInTheDocument();
    unmount();

    // Mock registry and messages with a related topic without modifying the real registry.
    topicRegistry["alarm-rule"] = {
      ...ORIGINAL_ALARM_RULE,
      related: [RELATED_TOPIC_ID],
    };
    topicRegistry[RELATED_TOPIC_ID] = {
      media: "image",
      steps: ["first"],
      problems: [],
      related: [],
    };

    const extendedMessages = {
      ...MESSAGES.tr,
      help: {
        ...MESSAGES.tr.help,
        topics: {
          ...MESSAGES.tr.help.topics,
          [RELATED_TOPIC_ID]: {
            title: "İlgili konu başlığı",
            summary: "İlgili konu özeti.",
            steps: {
              first: { title: "İlk adım", body: "İlk adım açıklaması." },
            },
            problems: {},
          },
        },
      },
      // The extra topic exists only in this test, so the real message type does not know it.
    } as unknown as Messages;

    const { rerender } = render(
      <NextIntlClientProvider locale="tr" timeZone="Europe/Istanbul" messages={extendedMessages}>
        <HelpPanel topic="alarm-rule" onClose={onClose} modal={false} />
      </NextIntlClientProvider>,
    );

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    expect(
      within(dialog).getByRole("heading", { level: 3, name: MESSAGES.tr.help.ui.relatedHeading }),
    ).toBeInTheDocument();

    dialog.scrollTop = 240;
    const relatedButton = within(dialog).getByRole("button", { name: "İlgili konu başlığı" });
    await user.click(relatedButton);

    expect(onClose).not.toHaveBeenCalled();
    const newTitle = within(dialog).getByRole("heading", { level: 2, name: "İlgili konu başlığı" });
    expect(dialog).toHaveAccessibleName("İlgili konu başlığı");
    expect(dialog).toHaveTextContent("İlgili konu özeti.");
    expect(dialog.scrollTop).toBe(0);
    expect(newTitle).toHaveFocus();

    // Follows the topic prop when it changes.
    rerender(
      <NextIntlClientProvider locale="tr" timeZone="Europe/Istanbul" messages={extendedMessages}>
        <HelpPanel topic={RELATED_TOPIC_ID} onClose={onClose} modal={false} />
      </NextIntlClientProvider>,
    );
    rerender(
      <NextIntlClientProvider locale="tr" timeZone="Europe/Istanbul" messages={extendedMessages}>
        <HelpPanel topic="alarm-rule" onClose={onClose} modal={false} />
      </NextIntlClientProvider>,
    );
    expect(screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title })).toBeInTheDocument();
  });

  it("stops click, submit, and keydown from bubbling to a host form", async () => {
    const user = userEvent.setup();
    const onFormClick = vi.fn();
    const onFormSubmit = vi.fn();
    const onFormKeyDown = vi.fn();

    render(
      <form
        onClick={onFormClick}
        onSubmit={(event) => {
          event.preventDefault();
          onFormSubmit();
        }}
        onKeyDown={onFormKeyDown}
      >
        <HelpButton topic="alarm-rule" />
      </form>,
    );

    await user.click(screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" }));
    onFormClick.mockClear();
    onFormSubmit.mockClear();
    onFormKeyDown.mockClear();

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    const problemButton = within(dialog).getByRole("button", {
      name: ALARM_RULE_TEXT.problems["no-alarm"].question,
    });

    await user.click(problemButton);
    fireEvent.submit(dialog);
    fireEvent.keyDown(problemButton, { key: "Enter" });
    fireEvent.keyDown(problemButton, { key: "Escape" });

    expect(onFormClick).not.toHaveBeenCalled();
    expect(onFormSubmit).not.toHaveBeenCalled();
    expect(onFormKeyDown).not.toHaveBeenCalled();
  });

  it("closes a Dropdown on mousedown in docked help without closing an open Modal", async () => {
    const user = userEvent.setup();
    const onModalClose = vi.fn();
    const problemName = ALARM_RULE_TEXT.problems["no-alarm"].question;

    function Harness() {
      const [modalOpen, setModalOpen] = useState(false);
      return (
        <div>
          <Dropdown
            label="İşlemler"
            items={[{ value: "a", label: "Seçenek" }]}
            onSelect={vi.fn()}
            trigger={<button type="button">Menü</button>}
          />
          <HelpButton topic="alarm-rule" />
          <button type="button" onClick={() => setModalOpen(true)}>
            Pencere aç
          </button>
          <Modal
            isOpen={modalOpen}
            onClose={() => {
              onModalClose();
              setModalOpen(false);
            }}
            title="Açık pencere"
            help={<HelpButton topic="alarm-rule" />}
          >
            <p>İçerik</p>
          </Modal>
        </div>
      );
    }

    render(<Harness />);
    await user.click(screen.getByRole("button", { name: `Yardım: ${ALARM_RULE_TEXT.title}` }));
    const panel = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });

    // Dropdown closes on native document mousedown when clicking inside the docked panel.
    await user.click(screen.getByRole("button", { name: "Menü" }));
    expect(screen.getByRole("menu", { name: "İşlemler" })).toBeInTheDocument();
    fireEvent.mouseDown(within(panel).getByRole("heading", { level: 2 }));
    expect(screen.queryByRole("menu")).not.toBeInTheDocument();
    expect(panel).toBeInTheDocument();

    // Clicking inside the panel still does not close an open Modal.
    await user.click(screen.getByRole("button", { name: "Pencere aç" }));
    const modal = screen.getByRole("dialog", { name: "Açık pencere" });
    await user.click(within(panel).getByRole("button", { name: problemName }));
    expect(onModalClose).not.toHaveBeenCalled();
    expect(modal).toBeInTheDocument();

    // Also verify when the panel is portaled from the Modal's own HelpButton and mousedown
    // bubbles through React's tree to the scrim handler.
    const modalHelpButton = within(modal).getByRole("button", {
      name: `Yardım: ${ALARM_RULE_TEXT.title}`,
    });
    await user.click(modalHelpButton);
    await user.click(modalHelpButton);
    const ownPanel = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    await user.click(within(ownPanel).getByRole("button", { name: problemName }));
    expect(onModalClose).not.toHaveBeenCalled();
    expect(modal).toBeInTheDocument();
  });

  it("restores body scrolling after the help panel and then its host dialog close", async () => {
    const user = userEvent.setup();
    render(<HostDialog />);

    await user.click(screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" }));
    expect(document.body.style.overflow).toBe("hidden");

    await user.keyboard("{Escape}");
    expect(document.body.style.overflow).toBe("hidden");
    await user.keyboard("{Escape}");

    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(document.body.style.overflow).toBe("");
  });

  it("restores body scrolling when the host dialog closes while help is open", async () => {
    const user = userEvent.setup();
    const { rerender } = render(<HostDialog />);

    await user.click(screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" }));
    rerender(<HostDialog isOpen={false} />);

    // The exit animation keeps the dialog's content, help panel included, mounted for a while.
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(document.body.style.overflow).toBe("");
  });

  it("restores body scrolling when the whole tree unmounts with help open", async () => {
    const user = userEvent.setup();
    const { unmount } = render(<HostDialog />);

    await user.click(screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" }));
    unmount();

    expect(document.body.style.overflow).toBe("");
  });

  it("closes a modal panel on Escape while focus is outside of it", async () => {
    const user = userEvent.setup();
    mockDesktopMedia(false);
    render(<HelpButton topic="alarm-rule" />);

    await user.click(screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" }));
    act(() => {
      (document.activeElement as HTMLElement).blur();
    });
    expect(document.body).toHaveFocus();
    await user.keyboard("{Escape}");

    expect(screen.queryByRole("dialog", { name: ALARM_RULE_TEXT.title })).not.toBeInTheDocument();
  });

  it("stays below a dialog opened over it when the viewport shrinks", async () => {
    const user = userEvent.setup();
    const viewport = mockDesktopMedia(true);

    function PageWithDialog() {
      const [open, setOpen] = useState(false);
      return (
        <>
          <HelpButton topic="alarm-rule" />
          <button type="button" onClick={() => setOpen(true)}>
            Pencere aç
          </button>
          <Modal isOpen={open} onClose={() => setOpen(false)} title="Üstteki pencere">
            <input aria-label="Kural adı" autoFocus />
          </Modal>
        </>
      );
    }

    render(<PageWithDialog />);
    await user.click(screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" }));
    const panel = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    await user.click(screen.getByRole("button", { name: "Pencere aç" }));
    const modal = screen.getByRole("dialog", { name: "Üstteki pencere" });
    const input = screen.getByLabelText("Kural adı");
    expect(input).toHaveFocus();
    expect(modal).toHaveAttribute("aria-owns", panel.id);
    expect(panel.parentElement).toHaveClass("z-[65]");

    act(() => {
      viewport.setDesktop(false);
    });

    expect(panel).not.toHaveAttribute("aria-modal");
    expect(panel.parentElement).toHaveClass("z-50");
    expect(panel.parentElement).not.toHaveClass("z-[65]");
    expect(modal).not.toHaveAttribute("aria-owns");
    expect(input).toHaveFocus();

    // Once the dialog is gone the narrow screen gets the modal panel after all.
    await user.keyboard("{Escape}");
    await waitFor(() => expect(panel).toHaveAttribute("aria-modal", "true"));
    expect(panel.parentElement).toHaveClass("z-[65]");
    expect(panel.contains(document.activeElement)).toBe(true);
    expect(document.body.style.overflow).toBe("hidden");
  });

  it("moves focus from the panel into the open dialog when the viewport shrinks", async () => {
    const user = userEvent.setup();
    const viewport = mockDesktopMedia(true);

    function PageWithDialog() {
      const [open, setOpen] = useState(false);
      return (
        <>
          <HelpButton topic="alarm-rule" />
          <button type="button" onClick={() => setOpen(true)}>
            Pencere aç
          </button>
          <Modal isOpen={open} onClose={() => setOpen(false)} title="Üstteki pencere">
            <input aria-label="Kural adı" autoFocus />
          </Modal>
        </>
      );
    }

    render(<PageWithDialog />);
    await user.click(screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" }));
    const panel = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    await user.click(screen.getByRole("button", { name: "Pencere aç" }));
    const modal = screen.getByRole("dialog", { name: "Üstteki pencere" });

    // Move focus into the docked panel before shrinking the viewport.
    const problemButton = within(panel).getByRole("button", {
      name: ALARM_RULE_TEXT.problems["no-alarm"].question,
    });
    await user.click(problemButton);
    expect(panel.contains(document.activeElement)).toBe(true);

    act(() => {
      viewport.setDesktop(false);
    });

    expect(panel).not.toHaveAttribute("aria-modal");
    expect(panel.parentElement).toHaveClass("z-50");
    expect(panel.parentElement).not.toHaveClass("z-[65]");
    expect(modal).not.toHaveAttribute("aria-owns");
    expect(panel.contains(document.activeElement)).toBe(false);
    expect(modal.contains(document.activeElement)).toBe(true);
    expect(within(modal).getByLabelText("Kural adı")).toHaveFocus();

    // Escape now closes the topmost dialog instead of the hidden panel behind it.
    await user.keyboard("{Escape}");
    await waitFor(() =>
      expect(screen.queryByRole("dialog", { name: "Üstteki pencere" })).not.toBeInTheDocument(),
    );
    await waitFor(() => expect(panel).toHaveAttribute("aria-modal", "true"));
    expect(panel.contains(document.activeElement)).toBe(true);
  });

  it("animates the panel and scrim when motion is on", () => {
    render(<HelpPanel topic="alarm-rule" onClose={() => {}} modal />);

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    const scrim = dialog.previousElementSibling as HTMLElement;
    expect(dialog).toHaveStyle({ animation: "slide-in-right var(--t-2) var(--ease) both" });
    expect(scrim).toHaveStyle({ animation: "fade var(--t-1) var(--ease) both" });
  });

  it("disables panel and scrim animations when motion is off", () => {
    document.documentElement.dataset.motion = "off";
    render(<HelpPanel topic="alarm-rule" onClose={() => {}} modal />);

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    const scrim = dialog.previousElementSibling as HTMLElement;
    expect(dialog).toHaveStyle({ animation: "none" });
    expect(scrim).toHaveStyle({ animation: "none" });
  });
});

function makeVideoEntry(locale: "tr" | "en", theme: ThemeId, typeStartMs = 7_000): HelpMediaEntry {
  return {
    kind: "video",
    src: `/help/alarm-rule.${locale}.${theme}.mp4?v=0123456789`,
    poster: `/help/alarm-rule.${locale}.${theme}.webp?v=0123456789`,
    width: 960,
    height: 600,
    durationMs: 38_000,
    chapters: [
      { step: "open", startMs: 0 },
      { step: "type", startMs: typeStartMs },
      { step: "condition", startMs: 15_000 },
      { step: "channels", startMs: 22_000 },
      { step: "cooldown", startMs: 28_000 },
      { step: "save", startMs: 33_000 },
    ],
  };
}

function stubMediaElement() {
  const play = vi.spyOn(HTMLMediaElement.prototype, "play").mockResolvedValue(undefined);
  const pause = vi.spyOn(HTMLMediaElement.prototype, "pause").mockImplementation(() => {});
  const load = vi.spyOn(HTMLMediaElement.prototype, "load").mockImplementation(() => {});
  return {
    play,
    pause,
    load,
    restore() {
      play.mockRestore();
      pause.mockRestore();
      load.mockRestore();
    },
  };
}

describe("HelpPanel media and step sync", () => {
  let mediaStub: ReturnType<typeof stubMediaElement>;

  beforeEach(() => {
    mockDesktopMedia(true);
    signInAs("EDITOR");
    useUIStore.setState({ theme: DEFAULT_THEME });
    mediaStub = stubMediaElement();
  });

  afterEach(() => {
    mediaStub.restore();
    topicRegistry["alarm-rule"] = ORIGINAL_ALARM_RULE;
    delete topicRegistry[RELATED_TOPIC_ID];
    for (const key of Object.keys(mockManifest) as HelpTopicId[]) {
      delete mockManifest[key];
    }
    window.matchMedia = originalMatchMedia;
    document.body.style.overflow = "";
    useAuthStore.setState({ token: null, user: null });
    useUIStore.setState({ theme: DEFAULT_THEME });
  });

  it("does not render a media area when the manifest has no entry", () => {
    render(<HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />);

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    expect(dialog.querySelector("video")).toBeNull();
    expect(dialog.querySelector("img")).toBeNull();

    const stepsRegion = within(dialog).getByRole("region", {
      name: MESSAGES.tr.help.ui.stepsHeading,
    });
    const stepList = within(stepsRegion).getByRole("list");
    expect(within(stepList).getAllByRole("listitem")).toHaveLength(
      ORIGINAL_ALARM_RULE.steps.length,
    );
    expect(within(stepList).queryAllByRole("button")).toHaveLength(0);
  });

  it("seeks to the step timestamp and plays when a step is clicked", async () => {
    const user = userEvent.setup();
    mockManifest["alarm-rule"] = {
      tr: { sahil: makeVideoEntry("tr", "sahil") },
    };

    render(<HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />);

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    const video = dialog.querySelector("video")!;
    expect(video).not.toBeNull();
    expect(within(dialog).getByText("0:38")).toBeInTheDocument();
    expect(within(dialog).getByText("0:00")).toBeInTheDocument();
    expect(within(dialog).getByText("0:07")).toBeInTheDocument();
    expect(within(dialog).getByText("0:15")).toBeInTheDocument();

    // Before first play, no step is marked active.
    expect(dialog.querySelector('[aria-current="step"]')).toBeNull();

    Object.defineProperty(video, "readyState", { value: 1, configurable: true });
    const conditionButton = within(dialog).getByRole("button", {
      name: `Bu adımdan oynat: ${ALARM_RULE_TEXT.steps.condition.title}`,
    });
    await user.click(conditionButton);

    expect(video.currentTime).toBe(15);
    expect(mediaStub.play).toHaveBeenCalledOnce();
    expect(conditionButton).toHaveAttribute("aria-current", "step");
  });

  it("defers seek until loadedmetadata with preload none and swallows rejected play", async () => {
    const user = userEvent.setup();
    mockManifest["alarm-rule"] = {
      tr: { sahil: makeVideoEntry("tr", "sahil") },
    };

    render(<HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />);

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    const video = dialog.querySelector("video")!;
    expect(video.readyState).toBe(0);

    mediaStub.play.mockRejectedValueOnce(new DOMException("Not allowed", "NotAllowedError"));
    const typeButton = within(dialog).getByRole("button", {
      name: `Bu adımdan oynat: ${ALARM_RULE_TEXT.steps.type.title}`,
    });
    await user.click(typeButton);

    expect(mediaStub.load).toHaveBeenCalledOnce();
    expect(mediaStub.play).toHaveBeenCalledOnce();
    expect(video.currentTime).toBe(0);

    fireEvent.loadedMetadata(video);
    expect(video.currentTime).toBe(7);
  });

  it("sets aria-current on timeupdate and seeked and keeps the last step on ended", () => {
    mockManifest["alarm-rule"] = {
      tr: { sahil: makeVideoEntry("tr", "sahil") },
    };

    render(<HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />);

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    const video = dialog.querySelector("video")!;

    video.currentTime = 8;
    fireEvent.timeUpdate(video);

    const typeButton = within(dialog).getByRole("button", {
      name: `Bu adımdan oynat: ${ALARM_RULE_TEXT.steps.type.title}`,
    });
    expect(typeButton).toHaveAttribute("aria-current", "step");

    video.currentTime = 16;
    fireEvent.seeked(video);

    const conditionButton = within(dialog).getByRole("button", {
      name: `Bu adımdan oynat: ${ALARM_RULE_TEXT.steps.condition.title}`,
    });
    expect(conditionButton).toHaveAttribute("aria-current", "step");
    expect(typeButton).not.toHaveAttribute("aria-current");

    fireEvent.ended(video);
    const saveButton = within(dialog).getByRole("button", {
      name: `Bu adımdan oynat: ${ALARM_RULE_TEXT.steps.save.title}`,
    });
    expect(saveButton).toHaveAttribute("aria-current", "step");
  });

  it("shows the failure notice on video error and keeps all steps as plain text", () => {
    mockManifest["alarm-rule"] = {
      tr: { sahil: makeVideoEntry("tr", "sahil") },
    };

    render(<HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />);

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    const video = dialog.querySelector("video")!;

    video.currentTime = 8;
    fireEvent.timeUpdate(video);
    fireEvent.error(video);

    expect(dialog.querySelector("video")).toBeNull();
    expect(within(dialog).getByRole("status")).toHaveTextContent(MESSAGES.tr.help.ui.videoFailed);

    const stepsRegion = within(dialog).getByRole("region", {
      name: MESSAGES.tr.help.ui.stepsHeading,
    });
    const stepList = within(stepsRegion).getByRole("list");
    expect(within(stepList).getAllByRole("listitem")).toHaveLength(
      ORIGINAL_ALARM_RULE.steps.length,
    );
    expect(within(stepList).queryAllByRole("button")).toHaveLength(0);
    expect(dialog.querySelector('[aria-current="step"]')).toBeNull();
  });

  it("updates video src when locale changes without starting an unplayed video", () => {
    mockManifest["alarm-rule"] = {
      tr: { sahil: makeVideoEntry("tr", "sahil") },
      en: { sahil: makeVideoEntry("en", "sahil") },
    };

    const { rerender } = render(
      <NextIntlClientProvider locale="tr" messages={MESSAGES.tr} timeZone="Europe/Istanbul">
        <HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />
      </NextIntlClientProvider>,
    );

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    const video = dialog.querySelector("video")!;
    expect(video).toHaveAttribute("src", "/help/alarm-rule.tr.sahil.mp4?v=0123456789");
    expect(video).toHaveAttribute("poster", "/help/alarm-rule.tr.sahil.webp?v=0123456789");

    rerender(
      <NextIntlClientProvider locale="en" messages={MESSAGES.en} timeZone="Europe/Istanbul">
        <HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />
      </NextIntlClientProvider>,
    );

    expect(video).toHaveAttribute("src", "/help/alarm-rule.en.sahil.mp4?v=0123456789");
    expect(video).toHaveAttribute("poster", "/help/alarm-rule.en.sahil.webp?v=0123456789");
    expect(mediaStub.load).not.toHaveBeenCalled();
    expect(mediaStub.play).not.toHaveBeenCalled();
  });

  it("switches src from sahil to siyah and continues playing from the same step", () => {
    mockManifest["alarm-rule"] = {
      tr: {
        sahil: makeVideoEntry("tr", "sahil", 7_000),
        siyah: makeVideoEntry("tr", "siyah", 7_500),
      },
    };

    render(<HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />);

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    const video = dialog.querySelector("video")!;
    expect(video).toHaveAttribute("src", "/help/alarm-rule.tr.sahil.mp4?v=0123456789");

    // Start playing and advance into the middle of the "type" step.
    fireEvent.play(video);
    video.currentTime = 10;
    fireEvent.timeUpdate(video);

    act(() => {
      useUIStore.getState().setTheme("siyah");
    });

    expect(video).toHaveAttribute("src", "/help/alarm-rule.tr.siyah.mp4?v=0123456789");
    expect(mediaStub.load).toHaveBeenCalledOnce();
    expect(mediaStub.play).toHaveBeenCalledOnce();

    fireEvent.loadedMetadata(video);
    expect(video.currentTime).toBe(7.5);
    const typeButton = within(dialog).getByRole("button", {
      name: `Bu adımdan oynat: ${ALARM_RULE_TEXT.steps.type.title}`,
    });
    expect(typeButton).toHaveAttribute("aria-current", "step");
  });

  it("keeps a started but paused video paused at the same step when theme changes", () => {
    mockManifest["alarm-rule"] = {
      tr: {
        sahil: makeVideoEntry("tr", "sahil", 7_000),
        siyah: makeVideoEntry("tr", "siyah", 7_500),
      },
    };

    render(<HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />);

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    const video = dialog.querySelector("video")!;

    fireEvent.play(video);
    video.currentTime = 10;
    fireEvent.timeUpdate(video);
    fireEvent.pause(video);

    act(() => {
      useUIStore.getState().setTheme("siyah");
    });

    expect(video).toHaveAttribute("src", "/help/alarm-rule.tr.siyah.mp4?v=0123456789");
    expect(mediaStub.load).toHaveBeenCalledOnce();
    expect(mediaStub.play).not.toHaveBeenCalled();

    fireEvent.loadedMetadata(video);
    expect(video.currentTime).toBe(7.5);
    expect(mediaStub.play).not.toHaveBeenCalled();
  });

  it("resets error state and active step when navigating to a related topic", async () => {
    const user = userEvent.setup();
    topicRegistry["alarm-rule"] = {
      ...ORIGINAL_ALARM_RULE,
      related: [RELATED_TOPIC_ID],
    };
    topicRegistry[RELATED_TOPIC_ID] = {
      media: "video",
      steps: ["first"],
      problems: [],
      related: [],
    };
    mockManifest["alarm-rule"] = {
      tr: { sahil: makeVideoEntry("tr", "sahil") },
    };
    mockManifest[RELATED_TOPIC_ID] = {
      tr: {
        sahil: {
          kind: "video",
          src: "/help/related.tr.sahil.mp4?v=fedcba9876",
          poster: "/help/related.tr.sahil.webp?v=fedcba9876",
          width: 960,
          height: 600,
          durationMs: 12_000,
          chapters: [{ step: "first", startMs: 0 }],
        },
      },
    };

    const extendedMessages = {
      ...MESSAGES.tr,
      help: {
        ...MESSAGES.tr.help,
        topics: {
          ...MESSAGES.tr.help.topics,
          [RELATED_TOPIC_ID]: {
            title: "İlgili konu başlığı",
            summary: "İlgili konu özeti.",
            steps: {
              first: { title: "İlk adım", body: "İlk adım açıklaması." },
            },
            problems: {},
          },
        },
      },
    } as unknown as Messages;

    render(
      <NextIntlClientProvider locale="tr" timeZone="Europe/Istanbul" messages={extendedMessages}>
        <HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />
      </NextIntlClientProvider>,
    );

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    fireEvent.error(dialog.querySelector("video")!);
    expect(within(dialog).getByRole("status")).toBeInTheDocument();

    await user.click(within(dialog).getByRole("button", { name: "İlgili konu başlığı" }));

    expect(dialog).not.toHaveTextContent(MESSAGES.tr.help.ui.videoFailed);
    const relatedVideo = dialog.querySelector("video");
    expect(relatedVideo).toHaveAttribute("src", "/help/related.tr.sahil.mp4?v=fedcba9876");
    expect(dialog.querySelector('[aria-current="step"]')).toBeNull();
  });

  const stepButton = (step: "open" | "type") =>
    screen.getByRole("button", {
      name: `Bu adımdan oynat: ${ALARM_RULE_TEXT.steps[step].title}`,
    });

  function renderPlayingAtType(manifest: Partial<Record<ThemeId, HelpMediaEntry>>) {
    mockManifest["alarm-rule"] = { tr: manifest };
    render(<HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />);
    const video = document.querySelector("video")!;
    fireEvent.play(video);
    video.currentTime = 10;
    fireEvent.timeUpdate(video);
    return video;
  }

  const setTheme = (theme: ThemeId) => act(() => useUIStore.getState().setTheme(theme));

  const bothThemes = () => ({
    sahil: makeVideoEntry("tr", "sahil", 7_000),
    siyah: makeVideoEntry("tr", "siyah", 7_500),
  });

  it("keeps the step when timeupdate reports 0 right after the src swap", () => {
    mockManifest["alarm-rule"] = { tr: bothThemes() };

    // A parent's layout effect runs after the panel's own, but before any passive effect: the
    // earliest moment at which the browser can report the freshly loaded source.
    function ReportsZeroAfterSwap() {
      const theme = useUIStore((state) => state.theme);
      useLayoutEffect(() => {
        if (theme !== "siyah") return;
        const video = document.querySelector("video")!;
        video.currentTime = 0;
        fireEvent.timeUpdate(video);
      }, [theme]);
      return <HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />;
    }

    render(<ReportsZeroAfterSwap />);
    const video = document.querySelector("video")!;
    fireEvent.play(video);
    video.currentTime = 10;
    fireEvent.timeUpdate(video);

    setTheme("siyah");

    expect(stepButton("type")).toHaveAttribute("aria-current", "step");
    fireEvent.loadedMetadata(video);
    expect(video.currentTime).toBe(7.5);
  });

  it("keeps the step when the browser reads an exact seek slightly low", () => {
    const video = renderPlayingAtType(bothThemes());
    setTheme("siyah");
    fireEvent.loadedMetadata(video);

    video.currentTime = 7.5 - 0.000002;
    fireEvent.seeked(video);
    expect(stepButton("type")).toHaveAttribute("aria-current", "step");

    fireEvent.play(video);
    expect(stepButton("type")).toHaveAttribute("aria-current", "step");
  });

  it("stays paused when paused before the metadata arrives", async () => {
    mockManifest["alarm-rule"] = { tr: bothThemes() };
    render(<HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />);
    const video = document.querySelector("video")!;

    // pause() rejects the pending play() with an AbortError.
    mediaStub.play.mockRejectedValueOnce(new DOMException("Aborted", "AbortError"));
    fireEvent.click(stepButton("type"));
    fireEvent.pause(video);
    await act(() => Promise.resolve());
    fireEvent.loadedMetadata(video);

    expect(video.currentTime).toBe(7);
    expect(mediaStub.play).toHaveBeenCalledOnce();

    // A later source swap must not resume it either.
    setTheme("siyah");
    expect(mediaStub.play).toHaveBeenCalledOnce();
  });

  it("resets an active step when navigating to a related topic", () => {
    topicRegistry["alarm-rule"] = { ...ORIGINAL_ALARM_RULE, related: [RELATED_TOPIC_ID] };
    // Shares a step id with the first topic, so a step carried over would show up.
    topicRegistry[RELATED_TOPIC_ID] = {
      media: "video",
      steps: ["type"],
      problems: [],
      related: [],
    };
    mockManifest["alarm-rule"] = { tr: { sahil: makeVideoEntry("tr", "sahil") } };
    mockManifest[RELATED_TOPIC_ID] = {
      tr: {
        sahil: {
          ...makeVideoEntry("tr", "sahil"),
          src: "/help/related.tr.sahil.mp4?v=fedcba9876",
          chapters: [{ step: "type", startMs: 0 }],
        },
      },
    };
    const messages = {
      ...MESSAGES.tr,
      help: {
        ...MESSAGES.tr.help,
        topics: {
          ...MESSAGES.tr.help.topics,
          [RELATED_TOPIC_ID]: {
            title: "İlgili konu başlığı",
            summary: "İlgili konu özeti.",
            steps: { type: { title: "İlk adım", body: "İlk adım açıklaması." } },
            problems: {},
          },
        },
      },
    } as unknown as Messages;

    render(
      <NextIntlClientProvider locale="tr" timeZone="Europe/Istanbul" messages={messages}>
        <HelpPanel topic="alarm-rule" onClose={() => {}} modal={false} />
      </NextIntlClientProvider>,
    );
    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    const video = dialog.querySelector("video")!;
    video.currentTime = 8;
    fireEvent.timeUpdate(video);
    expect(stepButton("type")).toHaveAttribute("aria-current", "step");

    fireEvent.click(within(dialog).getByRole("button", { name: "İlgili konu başlığı" }));

    expect(dialog.querySelector('[aria-current="step"]')).toBeNull();
  });

  it("forgets the step when the new theme has no recording", () => {
    renderPlayingAtType({ sahil: makeVideoEntry("tr", "sahil") });

    setTheme("siyah");
    expect(document.querySelector("video")).toBeNull();
    setTheme("sahil");

    expect(stepButton("type")).not.toHaveAttribute("aria-current");
  });

  it("offers the video again when the theme changes after a failure", () => {
    const video = renderPlayingAtType(bothThemes());
    fireEvent.error(video);
    expect(document.querySelector("video")).toBeNull();

    setTheme("siyah");

    expect(document.querySelector("video")).toHaveAttribute(
      "src",
      "/help/alarm-rule.tr.siyah.mp4?v=0123456789",
    );
    expect(screen.queryByText(MESSAGES.tr.help.ui.videoFailed)).not.toBeInTheDocument();
  });

  it("keeps a playing video running when a dialog mounts with the same topic", async () => {
    const user = userEvent.setup();
    mockManifest["alarm-rule"] = { tr: { sahil: makeVideoEntry("tr", "sahil") } };

    function PageWithSameTopicDialog() {
      const [open, setOpen] = useState(false);
      return (
        <div>
          <HelpButton topic="alarm-rule" />
          <button type="button" onClick={() => setOpen(true)}>
            Pencere aç
          </button>
          <Modal
            isOpen={open}
            onClose={() => setOpen(false)}
            title="Aynı konu penceresi"
            help={<HelpButton topic="alarm-rule" />}
          >
            <input aria-label="Ad" autoFocus />
          </Modal>
        </div>
      );
    }

    render(<PageWithSameTopicDialog />);
    await user.click(screen.getByRole("button", { name: `Yardım: ${ALARM_RULE_TEXT.title}` }));
    const panel = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    const video = panel.querySelector("video")!;
    fireEvent.play(video);
    video.currentTime = 10;
    fireEvent.timeUpdate(video);
    expect(stepButton("type")).toHaveAttribute("aria-current", "step");
    mediaStub.load.mockClear();

    await user.click(screen.getByRole("button", { name: "Pencere aç" }));
    expect(screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title })).toBe(panel);
    expect(panel.querySelector("video")).toBe(video);
    expect(mediaStub.load).not.toHaveBeenCalled();
    expect(stepButton("type")).toHaveAttribute("aria-current", "step");

    await user.keyboard("{Escape}");
    await waitFor(() =>
      expect(screen.queryByRole("dialog", { name: "Aynı konu penceresi" })).not.toBeInTheDocument(),
    );
    expect(panel.querySelector("video")).toBe(video);
    expect(stepButton("type")).toHaveAttribute("aria-current", "step");
  });
});

describe("HelpPanel page docking", () => {
  const docked = () => document.documentElement.hasAttribute("data-help-docked");
  const panel = (modal: boolean) => (
    <HelpPanel topic="alarm-rule" onClose={() => {}} modal={modal} />
  );

  beforeEach(() => {
    signInAs("EDITOR");
  });

  afterEach(() => {
    window.matchMedia = originalMatchMedia;
    document.body.style.overflow = "";
    useAuthStore.setState({ token: null, user: null });
  });

  it("marks the document while a non-modal panel is open and clears it on unmount", () => {
    const { unmount } = render(panel(false));
    expect(docked()).toBe(true);

    unmount();
    expect(docked()).toBe(false);
  });

  it("never marks the document for a modal panel", () => {
    render(panel(true));

    expect(docked()).toBe(false);
  });

  it("follows the panel as it turns modal and back", () => {
    const { rerender } = render(panel(false));

    rerender(panel(true));
    expect(docked()).toBe(false);

    rerender(panel(false));
    expect(docked()).toBe(true);
  });

  it.each([
    ["the first", false, true],
    ["the second", true, false],
  ])("stays marked while %s of two panels is still open", (_label, keepFirst, keepSecond) => {
    function TwoPanels({ first, second }: { first: boolean; second: boolean }) {
      return (
        <>
          {first && panel(false)}
          {second && panel(false)}
        </>
      );
    }

    const { rerender } = render(<TwoPanels first second />);
    rerender(<TwoPanels first={keepFirst} second={keepSecond} />);
    expect(docked()).toBe(true);

    rerender(<TwoPanels first={false} second={false} />);
    expect(docked()).toBe(false);
  });

  it("takes its width from the property that the docked page rule uses", () => {
    render(panel(false));

    const dialog = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    expect(dialog).toHaveClass("sm:w-[var(--help-panel-w)]");
  });

  it("closes the previous docked panel when another opens without moving focus back", async () => {
    const user = userEvent.setup();
    mockDesktopMedia(true);
    const emailTopic = MESSAGES.tr.help.topics["notify-email"];
    const slackTopic = MESSAGES.tr.help.topics["notify-slack"];

    render(
      <div>
        <HelpButton topic="notify-email" />
        <HelpButton topic="notify-slack" />
      </div>,
    );

    const emailButton = screen.getByRole("button", { name: `Yardım: ${emailTopic.title}` });
    const slackButton = screen.getByRole("button", { name: `Yardım: ${slackTopic.title}` });

    await user.click(emailButton);
    expect(screen.getAllByRole("dialog")).toHaveLength(1);
    expect(screen.getByRole("dialog", { name: emailTopic.title })).toBeInTheDocument();
    expect(emailButton).toHaveAttribute("aria-expanded", "true");
    expect(slackButton).toHaveAttribute("aria-expanded", "false");
    expect(docked()).toBe(true);

    const removeAttrSpy = vi.spyOn(document.documentElement, "removeAttribute");

    await user.click(slackButton);
    expect(screen.getAllByRole("dialog")).toHaveLength(1);
    const slackDialog = screen.getByRole("dialog", { name: slackTopic.title });
    expect(slackDialog).toBeInTheDocument();
    expect(emailButton).toHaveAttribute("aria-expanded", "false");
    expect(slackButton).toHaveAttribute("aria-expanded", "true");
    expect(slackDialog.contains(document.activeElement)).toBe(true);
    expect(emailButton).not.toHaveFocus();
    expect(docked()).toBe(true);
    expect(removeAttrSpy).not.toHaveBeenCalledWith("data-help-docked");

    removeAttrSpy.mockRestore();

    await user.keyboard("{Escape}");
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(slackButton).toHaveAttribute("aria-expanded", "false");
    expect(slackButton).toHaveFocus();
    expect(docked()).toBe(false);
  });

  it("overrides the docked panel for a dialog HelpButton and lets it toggle", async () => {
    const user = userEvent.setup();
    mockDesktopMedia(true);
    const triageTopic = MESSAGES.tr.help.topics["alarm-triage"];

    function PageWithDialogHelp() {
      const [open, setOpen] = useState(false);
      return (
        <div>
          <HelpButton topic="alarm-triage" />
          <button type="button" onClick={() => setOpen(true)}>
            Pencere aç
          </button>
          <Modal
            isOpen={open}
            onClose={() => setOpen(false)}
            title="Ev sahibi pencere"
            help={<HelpButton topic="alarm-rule" />}
          >
            <input aria-label="Kural adı" autoFocus />
          </Modal>
        </div>
      );
    }

    render(<PageWithDialogHelp />);
    const pageHelpButton = screen.getByRole("button", { name: `Yardım: ${triageTopic.title}` });
    await user.click(pageHelpButton);
    const panel = screen.getByRole("dialog", { name: triageTopic.title });
    expect(docked()).toBe(true);

    const openDialogButton = screen.getByRole("button", { name: "Pencere aç" });
    await user.click(openDialogButton);

    const modalDialog = screen.getByRole("dialog", { name: "Ev sahibi pencere" });
    const nameInput = within(modalDialog).getByLabelText("Kural adı");
    const modalHelpButton = within(modalDialog).getByRole("button", {
      name: `Yardım: ${ALARM_RULE_TEXT.title}`,
    });

    // Same panel element switches topic without remounting or stealing focus from the dialog.
    expect(screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title })).toBe(panel);
    expect(panel).not.toHaveAttribute("aria-modal");
    expect(nameInput).toHaveFocus();
    expect(modalDialog).toHaveAttribute("aria-owns", panel.id);
    expect(modalHelpButton).toHaveAttribute("aria-expanded", "true");
    expect(docked()).toBe(true);

    // Clicking the dialog's HelpButton closes the docked panel and keeps focus on the clicked button.
    await user.click(modalHelpButton);
    expect(screen.queryByRole("dialog", { name: ALARM_RULE_TEXT.title })).not.toBeInTheDocument();
    expect(modalHelpButton).toHaveFocus();
    expect(modalHelpButton).toHaveAttribute("aria-expanded", "false");
    expect(pageHelpButton).toHaveAttribute("aria-expanded", "false");
    expect(modalDialog).not.toHaveAttribute("aria-owns");
    expect(docked()).toBe(false);

    // Clicking it again opens its own docked panel beside the dialog, which closes with the dialog.
    await user.click(modalHelpButton);
    const ownPanel = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    expect(ownPanel).not.toHaveAttribute("aria-modal");
    expect(modalDialog).toHaveAttribute("aria-owns", ownPanel.id);
    expect(modalHelpButton).toHaveAttribute("aria-expanded", "true");
    expect(docked()).toBe(true);

    nameInput.focus();
    await user.keyboard("{Escape}");
    await waitFor(() =>
      expect(screen.queryByRole("dialog", { name: "Ev sahibi pencere" })).not.toBeInTheDocument(),
    );
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(openDialogButton).toHaveFocus();
    expect(docked()).toBe(false);
  });

  it("stacks nested overrides, follows wizard steps, and restores on Escape", async () => {
    const user = userEvent.setup();
    mockDesktopMedia(true);
    const triageTopic = MESSAGES.tr.help.topics["alarm-triage"];
    const sourceChoose = MESSAGES.tr.help.topics["source-choose"];
    const sourceHttp = MESSAGES.tr.help.topics["source-http"];
    const apiKey = MESSAGES.tr.help.topics["api-key"];

    function WizardAndNestedDialogs() {
      const [outerOpen, setOuterOpen] = useState(false);
      const [innerOpen, setInnerOpen] = useState(false);
      const [step, setStep] = useState<"source-choose" | "source-http">("source-choose");
      return (
        <div>
          <HelpButton topic="alarm-triage" />
          <button type="button" onClick={() => setOuterOpen(true)}>
            Sihirbazı aç
          </button>
          <Modal
            isOpen={outerOpen}
            onClose={() => setOuterOpen(false)}
            title="Kaynak sihirbazı"
            help={<HelpButton topic={step} />}
          >
            <button type="button" onClick={() => setStep("source-http")}>
              Sonraki adım
            </button>
            <button type="button" onClick={() => setInnerOpen(true)}>
              Anahtar penceresi
            </button>
          </Modal>
          <Modal
            isOpen={innerOpen}
            onClose={() => setInnerOpen(false)}
            title="Anahtar ekle"
            help={<HelpButton topic="api-key" />}
          >
            <input aria-label="Anahtar adı" autoFocus />
          </Modal>
        </div>
      );
    }

    render(<WizardAndNestedDialogs />);
    await user.click(screen.getByRole("button", { name: `Yardım: ${triageTopic.title}` }));
    const panel = screen.getByRole("dialog", { name: triageTopic.title });

    const opener = screen.getByRole("button", { name: "Sihirbazı aç" });
    await user.click(opener);
    const outerDialog = screen.getByRole("dialog", { name: "Kaynak sihirbazı" });
    expect(screen.getByRole("dialog", { name: sourceChoose.title })).toBe(panel);
    expect(outerDialog).toHaveAttribute("aria-owns", panel.id);

    // Updating the dialog HelpButton's topic prop updates the panel without stealing focus.
    const nextStepBtn = within(outerDialog).getByRole("button", { name: "Sonraki adım" });
    await user.click(nextStepBtn);
    expect(screen.getByRole("dialog", { name: sourceHttp.title })).toBe(panel);
    expect(nextStepBtn).toHaveFocus();

    // Nested dialog override wins and takes aria-owns.
    await user.click(within(outerDialog).getByRole("button", { name: "Anahtar penceresi" }));
    const innerDialog = screen.getByRole("dialog", { name: "Anahtar ekle" });
    expect(screen.getByRole("dialog", { name: apiKey.title })).toBe(panel);
    expect(innerDialog).toHaveAttribute("aria-owns", panel.id);
    expect(outerDialog).not.toHaveAttribute("aria-owns");
    expect(within(innerDialog).getByLabelText("Anahtar adı")).toHaveFocus();

    // Escape in inner dialog closes only inner dialog and restores outer dialog's topic & aria-owns.
    await user.keyboard("{Escape}");
    await waitFor(() =>
      expect(screen.queryByRole("dialog", { name: "Anahtar ekle" })).not.toBeInTheDocument(),
    );
    expect(screen.getByRole("dialog", { name: sourceHttp.title })).toBe(panel);
    expect(outerDialog).toHaveAttribute("aria-owns", panel.id);

    // Escape in outer dialog closes only it; panel stays open with page topic and no focus theft.
    await user.keyboard("{Escape}");
    await waitFor(() =>
      expect(screen.queryByRole("dialog", { name: "Kaynak sihirbazı" })).not.toBeInTheDocument(),
    );
    expect(screen.getByRole("dialog", { name: triageTopic.title })).toBe(panel);
    expect(opener).toHaveFocus();
  });

  it("applies an override when the dialog button mounts before the panel is claimed", () => {
    mockDesktopMedia(true);
    const triageTopic = MESSAGES.tr.help.topics["alarm-triage"];

    render(
      <div>
        <HelpButton topic="alarm-triage" />
        <Modal
          isOpen
          onClose={() => {}}
          title="Açık pencere"
          help={<HelpButton topic="alarm-rule" />}
        >
          içerik
        </Modal>
      </div>,
    );

    const dialog = screen.getByRole("dialog", { name: "Açık pencere" });
    const dialogHelpButton = within(dialog).getByRole("button", {
      name: `Yardım: ${ALARM_RULE_TEXT.title}`,
    });
    expect(dialogHelpButton).toHaveAttribute("aria-expanded", "false");

    const pageHelpButton = screen.getByRole("button", { name: `Yardım: ${triageTopic.title}` });
    fireEvent.click(pageHelpButton);

    expect(screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title })).toBeInTheDocument();
    expect(dialogHelpButton).toHaveAttribute("aria-expanded", "true");
  });

  it("keeps topic for plain dialogs, loops Tab, and keeps Esc focus in dialog", async () => {
    const user = userEvent.setup();
    mockDesktopMedia(true);

    function PageWithPlainDialog() {
      const [open, setOpen] = useState(false);
      return (
        <div>
          <button type="button">Sayfa düğmesi</button>
          <HelpButton topic="alarm-rule" />
          <button type="button" onClick={() => setOpen(true)}>
            Düz pencere aç
          </button>
          <Modal isOpen={open} onClose={() => setOpen(false)} title="Düz pencere">
            <input aria-label="Not" autoFocus />
            <button type="button">Kaydet</button>
          </Modal>
        </div>
      );
    }

    render(<PageWithPlainDialog />);
    const pageHelpButton = screen.getByRole("button", { name: `Yardım: ${ALARM_RULE_TEXT.title}` });
    await user.click(pageHelpButton);
    const panel = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });

    await user.click(screen.getByRole("button", { name: "Düz pencere aç" }));
    const dialog = screen.getByRole("dialog", { name: "Düz pencere" });
    const noteInput = within(dialog).getByLabelText("Not");
    const saveButton = within(dialog).getByRole("button", { name: "Kaydet" });
    const dialogClose = within(dialog).getByRole("button", { name: "Kapat" });
    const panelClose = within(panel).getByRole("button", { name: MESSAGES.tr.help.ui.close });
    const panelProblem = within(panel).getByRole("button", {
      name: ALARM_RULE_TEXT.problems["no-alarm"].question,
    });

    // Topic stays unchanged and dialog owns the companion panel.
    expect(screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title })).toBe(panel);
    expect(dialog).toHaveAttribute("aria-owns", panel.id);
    expect(noteInput).toHaveFocus();
    await user.type(noteInput, "taslak");

    // Tab runs dialog -> panel -> dialog, and Shift+Tab reverses, never visiting the page behind.
    await user.tab();
    expect(saveButton).toHaveFocus();
    await user.tab();
    expect(panelClose).toHaveFocus();
    await user.tab();
    expect(panelProblem).toHaveFocus();
    await user.tab();
    expect(dialogClose).toHaveFocus();

    await user.tab({ shift: true });
    expect(panelProblem).toHaveFocus();
    await user.tab({ shift: true });
    expect(panelClose).toHaveFocus();
    await user.tab({ shift: true });
    expect(saveButton).toHaveFocus();

    // Escape while focus is inside the panel closes only help and moves focus into the open dialog,
    // never back to the page's HelpButton behind the dialog.
    panelClose.focus();
    await user.keyboard("{Escape}");
    expect(screen.queryByRole("dialog", { name: ALARM_RULE_TEXT.title })).not.toBeInTheDocument();
    expect(dialog).toBeInTheDocument();
    expect(noteInput).toHaveValue("taslak");
    expect(dialog.contains(document.activeElement)).toBe(true);
    expect(pageHelpButton).not.toHaveFocus();
  });

  it("unregisters a docked panel when resizing turns it modal and re-registers it", async () => {
    const user = userEvent.setup();
    const viewport = mockDesktopMedia(true);
    const emailTopic = MESSAGES.tr.help.topics["notify-email"];
    const slackTopic = MESSAGES.tr.help.topics["notify-slack"];

    render(
      <div>
        <HelpButton topic="notify-email" />
        <HelpButton topic="notify-slack" />
      </div>,
    );

    await user.click(screen.getByRole("button", { name: `Yardım: ${emailTopic.title}` }));
    const emailDialog = screen.getByRole("dialog", { name: emailTopic.title });
    expect(docked()).toBe(true);

    act(() => {
      viewport.setDesktop(false);
    });
    expect(emailDialog).toHaveAttribute("aria-modal", "true");
    expect(docked()).toBe(false);

    act(() => {
      viewport.setDesktop(true);
    });
    expect(emailDialog).not.toHaveAttribute("aria-modal");
    expect(docked()).toBe(true);

    await user.click(screen.getByRole("button", { name: `Yardım: ${slackTopic.title}` }));
    expect(screen.getAllByRole("dialog")).toHaveLength(1);
    expect(screen.getByRole("dialog", { name: slackTopic.title })).toBeInTheDocument();
    expect(docked()).toBe(true);
  });
});

describe("HelpPanel focus restoration into open dialogs", () => {
  beforeEach(() => {
    mockDesktopMedia(true);
    signInAs("EDITOR");
  });

  afterEach(() => {
    window.matchMedia = originalMatchMedia;
    document.body.style.overflow = "";
    useAuthStore.setState({ token: null, user: null });
  });

  it("returns focus to the typed field after moving into the panel and pressing Escape", async () => {
    const user = userEvent.setup();

    function RuleDialogHarness() {
      const [open, setOpen] = useState(true);
      return (
        <Modal
          isOpen={open}
          onClose={() => setOpen(false)}
          title="Yeni kural"
          help={<HelpButton topic="alarm-rule" />}
        >
          <input aria-label="Kural adı" />
        </Modal>
      );
    }

    render(<RuleDialogHarness />);
    const dialog = screen.getByRole("dialog", { name: "Yeni kural" });
    const nameInput = within(dialog).getByLabelText("Kural adı");
    const helpBtn = within(dialog).getByRole("button", {
      name: `Yardım: ${ALARM_RULE_TEXT.title}`,
    });

    await user.type(nameInput, "Ödeme hatası");
    await user.click(helpBtn);
    const panel = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });

    // User resumes typing in the field, then moves into the panel and presses Escape.
    await user.click(nameInput);
    await user.type(nameInput, " 500");
    expect(nameInput).toHaveFocus();

    const panelClose = within(panel).getByRole("button", { name: MESSAGES.tr.help.ui.close });
    panelClose.focus();
    await user.keyboard("{Escape}");

    expect(screen.queryByRole("dialog", { name: ALARM_RULE_TEXT.title })).not.toBeInTheDocument();
    expect(dialog).toBeInTheDocument();
    expect(nameInput).toHaveFocus();
    expect(nameInput).toHaveValue("Ödeme hatası 500");
  });

  it("returns focus to the dialog's help button when it was the last focused control", async () => {
    const user = userEvent.setup();

    render(
      <Modal isOpen onClose={() => {}} title="Yeni kural" help={<HelpButton topic="alarm-rule" />}>
        <input aria-label="Kural adı" />
      </Modal>,
    );

    const dialog = screen.getByRole("dialog", { name: "Yeni kural" });
    const nameInput = within(dialog).getByLabelText("Kural adı");
    const helpBtn = within(dialog).getByRole("button", {
      name: `Yardım: ${ALARM_RULE_TEXT.title}`,
    });

    await user.type(nameInput, "Ödeme hatası");
    await user.click(helpBtn);
    const panel = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });

    await user.click(
      within(panel).getByRole("button", {
        name: ALARM_RULE_TEXT.problems["no-alarm"].question,
      }),
    );
    await user.keyboard("{Escape}");

    expect(screen.queryByRole("dialog", { name: ALARM_RULE_TEXT.title })).not.toBeInTheDocument();
    expect(helpBtn).toHaveFocus();
  });

  it("falls back to default dialog focus when the last focused element is removed", async () => {
    const user = userEvent.setup();

    function RemovableFieldDialog() {
      const [showField, setShowField] = useState(true);
      return (
        <div>
          <HelpButton topic="alarm-rule" />
          <Modal isOpen onClose={() => {}} title="Dinamik pencere">
            {showField && <input aria-label="Geçici alan" />}
          </Modal>
          <button type="button" onClick={() => setShowField(false)}>
            Dışarıdan kaldır
          </button>
        </div>
      );
    }

    render(<RemovableFieldDialog />);
    await user.click(screen.getByRole("button", { name: `Yardım: ${ALARM_RULE_TEXT.title}` }));
    const panel = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });
    const dialog = screen.getByRole("dialog", { name: "Dinamik pencere" });
    const closeBtn = within(dialog).getByRole("button", { name: "Kapat" });
    const tempInput = within(dialog).getByLabelText("Geçici alan");

    await user.click(tempInput);
    expect(tempInput).toHaveFocus();

    // Remove the field without focusing another element inside the dialog, then close help.
    fireEvent.click(screen.getByRole("button", { name: "Dışarıdan kaldır" }));
    expect(within(dialog).queryByLabelText("Geçici alan")).not.toBeInTheDocument();

    within(panel).getByRole("button", { name: MESSAGES.tr.help.ui.close }).focus();
    await user.keyboard("{Escape}");

    expect(screen.queryByRole("dialog", { name: ALARM_RULE_TEXT.title })).not.toBeInTheDocument();
    expect(closeBtn).toHaveFocus();
  });

  it("returns focus to the last focused control inside a plain Modal", async () => {
    const user = userEvent.setup();

    function PageWithPlainModal() {
      const [open, setOpen] = useState(false);
      return (
        <div>
          <HelpButton topic="alarm-rule" />
          <button type="button" onClick={() => setOpen(true)}>
            Pencereyi aç
          </button>
          <Modal isOpen={open} onClose={() => setOpen(false)} title="Düz pencere">
            <input aria-label="Not alanı" />
            <button type="button">Taslağı kaydet</button>
          </Modal>
        </div>
      );
    }

    render(<PageWithPlainModal />);
    await user.click(screen.getByRole("button", { name: `Yardım: ${ALARM_RULE_TEXT.title}` }));
    const panel = screen.getByRole("dialog", { name: ALARM_RULE_TEXT.title });

    await user.click(screen.getByRole("button", { name: "Pencereyi aç" }));
    const dialog = screen.getByRole("dialog", { name: "Düz pencere" });
    const noteInput = within(dialog).getByLabelText("Not alanı");

    await user.type(noteInput, "inceleme notu");
    expect(noteInput).toHaveFocus();

    await user.click(
      within(panel).getByRole("button", {
        name: ALARM_RULE_TEXT.problems["no-alarm"].question,
      }),
    );
    await user.keyboard("{Escape}");

    expect(screen.queryByRole("dialog", { name: ALARM_RULE_TEXT.title })).not.toBeInTheDocument();
    expect(noteInput).toHaveFocus();
    expect(noteInput).toHaveValue("inceleme notu");
  });
});
