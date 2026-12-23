import { describe, expect, it, vi } from "vitest";
import { MESSAGES } from "@/messages";
import { fireEvent, render, screen } from "@/test/rtl";
import type { HelpMediaEntry } from "../types/help.types";
import { HelpMedia } from "./HelpMedia";

const ALARM_RULE_TEXT = MESSAGES.tr.help.topics["alarm-rule"];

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
    expect(screen.getByText("0:38")).toBeInTheDocument();
  });

  it("renders an image with alt from title and summary", () => {
    render(
      <HelpMedia
        entry={IMAGE_ENTRY}
        title={ALARM_RULE_TEXT.title}
        summary={ALARM_RULE_TEXT.summary}
      />,
    );

    const img = screen.getByRole("img", {
      name: `${ALARM_RULE_TEXT.title} — ${ALARM_RULE_TEXT.summary}`,
    });
    expect(img).toHaveAttribute("src", IMAGE_ENTRY.src);
    expect(img).toHaveAttribute("width", "960");
    expect(img).toHaveAttribute("height", "600");
    expect(img.style.aspectRatio).toBe("960 / 600");
    expect(img.parentElement?.className).toContain("border-border-strong");
  });

  it("replaces the video with a status notice on error and recovers when src changes", () => {
    const onError = vi.fn();
    const { container, rerender } = render(
      <HelpMedia
        entry={VIDEO_ENTRY}
        title={ALARM_RULE_TEXT.title}
        summary={ALARM_RULE_TEXT.summary}
        onError={onError}
      />,
    );

    const video = container.querySelector("video")!;
    fireEvent.error(video);

    expect(onError).toHaveBeenCalledOnce();
    expect(container.querySelector("video")).toBeNull();
    expect(screen.getByRole("status")).toHaveTextContent(MESSAGES.tr.help.ui.videoFailed);

    rerender(
      <HelpMedia
        entry={{ ...VIDEO_ENTRY, src: "/help/alarm-rule.tr.siyah.mp4?v=abcdef1234" }}
        title={ALARM_RULE_TEXT.title}
        summary={ALARM_RULE_TEXT.summary}
        onError={onError}
      />,
    );

    expect(screen.queryByRole("status")).not.toBeInTheDocument();
    expect(container.querySelector("video")).toHaveAttribute(
      "src",
      "/help/alarm-rule.tr.siyah.mp4?v=abcdef1234",
    );
  });
});
