import { useState } from "react";
import { describe, expect, it, vi } from "vitest";
import { MESSAGES } from "@/messages";
import { fireEvent, render, screen } from "@/test/rtl";
import type { HelpMediaEntry } from "../types/help.types";
import { HelpMedia, type HelpMediaProps } from "./HelpMedia";

const ALARM_RULE_TEXT = MESSAGES.tr.help.topics["alarm-rule"];
const ALARM_RULE_ALT = `${ALARM_RULE_TEXT.title} — ${ALARM_RULE_TEXT.summary}`;
const VIDEO_FAILED = MESSAGES.tr.help.ui.videoFailed;
const OPEN_IMAGE = MESSAGES.tr.help.ui.openImage;

const VIDEO_ENTRY: HelpMediaEntry = {
  kind: "video",
  src: "/help/alarm-rule.tr.sahil.mp4?v=1234567890",
  poster: "/help/alarm-rule.tr.sahil.webp?v=1234567890",
  width: 960,
  height: 600,
  durationMs: 38_000,
  chapters: [{ step: "open", startMs: 0 }],
};

const IMAGE_ENTRY: HelpMediaEntry = {
  kind: "image",
  src: "/help/alarm-rule.tr.sahil.webp?v=1234567890",
  width: 960,
  height: 600,
};

describe("HelpMedia", () => {
  it("renders nothing when entry is null", () => {
    const { container } = render(
      <HelpMedia entry={null} title={ALARM_RULE_TEXT.title} summary={ALARM_RULE_TEXT.summary} />,
    );
    expect(container).toBeEmptyDOMElement();
  });

  it("renders video with controls, muted, playsInline, preload none, ratio, and duration", () => {
    const { container } = render(
      <HelpMedia
        entry={VIDEO_ENTRY}
        title={ALARM_RULE_TEXT.title}
        summary={ALARM_RULE_TEXT.summary}
      />,
    );

    const video = container.querySelector("video");
    expect(video).not.toBeNull();
    expect(video).toHaveAttribute("src", VIDEO_ENTRY.src);
    expect(video).toHaveAttribute("poster", VIDEO_ENTRY.poster);
    expect(video).toHaveAttribute("width", "960");
    expect(video).toHaveAttribute("height", "600");
    expect(video).toHaveAttribute("controls");
    expect(video).toHaveAttribute("playsinline");
    expect(video).toHaveAttribute("preload", "none");
    expect(video).toHaveAttribute("aria-label", ALARM_RULE_TEXT.title);
    expect(video).not.toHaveAttribute("autoplay");
    expect(video?.muted).toBe(true);
    expect(video?.style.aspectRatio).toBe("960 / 600");
    expect(video?.parentElement?.className).toContain("border-border-strong");
    expect(screen.queryByRole("link")).not.toBeInTheDocument();
    expect(screen.getByText("0:38")).toBeInTheDocument();
  });

  it("wraps an image in a full-size link with alt as name and openImage as description", () => {
    render(
      <HelpMedia
        entry={IMAGE_ENTRY}
        title={ALARM_RULE_TEXT.title}
        summary={ALARM_RULE_TEXT.summary}
      />,
    );

    const link = screen.getByRole("link", { name: ALARM_RULE_ALT });
    expect(link).toHaveAccessibleDescription(OPEN_IMAGE);
    expect(link).toHaveAttribute("href", IMAGE_ENTRY.src);
    expect(link).toHaveAttribute("target", "_blank");
    expect(link).toHaveAttribute("rel", "noopener");
    expect(link.className).not.toContain("outline-none");

    const img = screen.getByRole("img", { name: ALARM_RULE_ALT });
    expect(link).toContainElement(img);
    expect(img).toHaveAttribute("src", IMAGE_ENTRY.src);
    expect(img).toHaveAttribute("width", "960");
    expect(img).toHaveAttribute("height", "600");
    expect(img.style.aspectRatio).toBe("960 / 600");
    expect(img.parentElement?.className).toContain("border-border-strong");
  });

  const media = (props: Partial<HelpMediaProps> = {}) => (
    <HelpMedia
      entry={VIDEO_ENTRY}
      title={ALARM_RULE_TEXT.title}
      summary={ALARM_RULE_TEXT.summary}
      {...props}
    />
  );

  /** Holds the failure state the way the playback hook does. */
  function FailingMedia(props: Partial<HelpMediaProps>) {
    const [failed, setFailed] = useState(false);
    return media({ ...props, failed, onError: () => setFailed(true) });
  }

  it("replaces a failed image with the notice and omits the link", () => {
    const onError = vi.fn();
    const { container, rerender } = render(media({ entry: IMAGE_ENTRY, onError }));

    fireEvent.error(screen.getByRole("img"));
    expect(onError).toHaveBeenCalledOnce();

    rerender(media({ entry: IMAGE_ENTRY, onError, failed: true }));
    expect(screen.queryByRole("link")).not.toBeInTheDocument();
    expect(container.querySelector("img")).toBeNull();
    expect(screen.getByRole("status")).toHaveTextContent(VIDEO_FAILED);

    rerender(media({ entry: IMAGE_ENTRY, onError, failed: false }));
    expect(screen.getByRole("link", { name: ALARM_RULE_ALT })).toHaveAccessibleDescription(
      OPEN_IMAGE,
    );
    expect(screen.queryByText(VIDEO_FAILED)).not.toBeInTheDocument();
  });

  it("moves focus to the notice when the focused image link fails", () => {
    render(<FailingMedia entry={IMAGE_ENTRY} />);
    const link = screen.getByRole("link", { name: ALARM_RULE_ALT });
    link.focus();
    expect(link).toHaveFocus();

    fireEvent.error(screen.getByRole("img"));

    const notice = screen.getByText(VIDEO_FAILED).closest("[tabindex='-1']");
    expect(notice).toHaveFocus();
  });

  it("replaces the video with the notice while failed", () => {
    const onError = vi.fn();
    const { container, rerender } = render(media({ onError }));

    fireEvent.error(container.querySelector("video")!);
    expect(onError).toHaveBeenCalledOnce();

    rerender(media({ onError, failed: true }));
    expect(container.querySelector("video")).toBeNull();
    expect(screen.getByRole("status")).toHaveTextContent(VIDEO_FAILED);

    rerender(media({ onError, failed: false }));
    expect(container.querySelector("video")).not.toBeNull();
    expect(screen.queryByText(VIDEO_FAILED)).not.toBeInTheDocument();
  });

  it("announces the failure through a status region that exists beforehand", () => {
    const { container } = render(<FailingMedia />);
    const status = screen.getByRole("status");
    expect(status).toBeEmptyDOMElement();
    // Out of the flow while empty, so it adds no gap to the panel.
    expect(status).toHaveClass("sr-only");

    fireEvent.error(container.querySelector("video")!);

    expect(screen.getByRole("status")).toBe(status);
    expect(status).toHaveTextContent(VIDEO_FAILED);
    expect(status).not.toHaveClass("sr-only");
  });

  it("moves focus to the notice when the focused video is removed", () => {
    const { container } = render(<FailingMedia />);
    const video = container.querySelector("video")!;
    video.tabIndex = -1; // jsdom does not focus a video by itself
    video.focus();
    expect(video).toHaveFocus();

    fireEvent.error(video);

    const notice = screen.getByText(VIDEO_FAILED).closest("[tabindex='-1']");
    expect(notice).toHaveFocus();
  });

  it("leaves focus alone when the failing video did not have it", () => {
    const { container } = render(<FailingMedia />);

    fireEvent.error(container.querySelector("video")!);

    expect(document.body).toHaveFocus();
  });

  it("shows the duration badge only until the first play", () => {
    const onPlay = vi.fn();
    const { container } = render(media({ onPlay }));
    expect(screen.getByText("0:38")).toBeInTheDocument();

    const video = container.querySelector("video")!;
    fireEvent.play(video);
    fireEvent.pause(video);

    expect(onPlay).toHaveBeenCalledOnce();
    expect(screen.queryByText("0:38")).not.toBeInTheDocument();
  });
});
