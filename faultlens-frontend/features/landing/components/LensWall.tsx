"use client";

import { useEffect, useRef, useState, type RefObject } from "react";
import { useTranslations } from "next-intl";
import { Pause, Play } from "lucide-react";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import {
  ERROR_ROW_END,
  ERROR_ROW_START,
  LOG_WALL_ROWS,
  type LogSeverity,
} from "@/features/landing/data/logWall";
import styles from "./LensWall.module.css";

const ROW_HEIGHT = 26;
const PAD_TOP = 12;
const DESKTOP_BP = 1024;
const LENS_R_DESKTOP = 180;
const LENS_R_PHONE = 120;
const PHRASE_HALF_W = 104;
const MOBILE_SHIFT = 104;
const DRIFT_CYCLE_MS = 11_000;
const REST_MS = 2_600;
const LERP = 0.12;

const SEV_CLASS: Record<LogSeverity, string> = {
  DEBUG: styles.sevDebug,
  INFO: styles.sevInfo,
  WARN: styles.sevWarn,
  ERROR: styles.sevError,
};

function clamp(value: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, value));
}

function easeInOut(t: number): number {
  return t < 0.5 ? 2 * t * t : 1 - Math.pow(-2 * t + 2, 2) / 2;
}

function getGeometry(el: HTMLDivElement, textEl: HTMLSpanElement | null, isDesktop: boolean) {
  const rect = el.getBoundingClientRect();
  const width = rect.width || 1000;
  const height = rect.height || 640;
  const r = isDesktop ? LENS_R_DESKTOP : LENS_R_PHONE;
  const shift = isDesktop ? 0 : MOBILE_SHIFT;
  const errorMidIndex = (ERROR_ROW_START + ERROR_ROW_END + 1) / 2;
  const errorCenterY = PAD_TOP + errorMidIndex * ROW_HEIGHT - shift;

  // Measure the real error text column from the DOM instead of guessing viewport percentages.
  const textRect = textEl?.getBoundingClientRect();
  const hasLayout = textRect !== undefined && (textRect.width > 0 || textRect.left !== 0);
  const textLeft = hasLayout ? textRect.left - rect.left : isDesktop ? width * 0.65 : 72;
  const padLeft =
    textEl?.parentElement !== null && textEl?.parentElement !== undefined
      ? parseFloat(getComputedStyle(textEl.parentElement).paddingLeft) || 0
      : 0;

  const minX = isDesktop ? Math.max(r + 12, padLeft + r) : r + 8;
  const maxX = Math.max(minX, width - r - 8);
  const minY = r + 16;
  const maxY = Math.max(minY, height - r - 12);
  const restX = clamp(textLeft + PHRASE_HALF_W, minX, maxX);
  const restY = clamp(errorCenterY, minY, maxY);
  return { r, minX, maxX, minY, maxY, restX, restY, errorCenterY };
}

function LogRows({
  focus,
  errorTextRef,
}: {
  focus: boolean;
  errorTextRef?: RefObject<HTMLSpanElement | null>;
}) {
  return (
    <div className={styles.rows}>
      {LOG_WALL_ROWS.map((row, idx) => (
        <div
          key={`${row.time}-${idx}`}
          className={focus && row.isError ? `${styles.row} ${styles.errorRow}` : styles.row}
        >
          <span className={styles.time}>{row.time}</span>
          <span className={focus ? `${styles.sev} ${SEV_CLASS[row.sev]}` : styles.sev}>
            {row.sev}
          </span>
          <span className={styles.service}>{row.service}</span>
          <span ref={idx === ERROR_ROW_START ? errorTextRef : undefined} className={styles.text}>
            {row.text}
          </span>
        </div>
      ))}
    </div>
  );
}

interface LensWallProps {
  /** Hero section ref so fine-pointer tracking works across the whole hero area. */
  sectionRef?: RefObject<HTMLElement | null>;
}

/**
 * Raw log wall with a moving circular lens. Base and focus layers share identical row
 * coordinates; the focus layer is clipped to `--lens-x`/`--lens-y`/`--lens-r` updated
 * directly on the DOM node inside rAF (no React re-renders per frame).
 */
export function LensWall({ sectionRef }: LensWallProps) {
  const t = useTranslations("landing.hero");
  const motion = useMotionAllowed();
  const wallRef = useRef<HTMLDivElement>(null);
  const errorTextRef = useRef<HTMLSpanElement>(null);
  const [paused, setPaused] = useState(false);
  const [onScreen, setOnScreen] = useState(true);
  const [tabVisible, setTabVisible] = useState(true);

  useEffect(() => {
    const el = wallRef.current;
    if (!el || typeof IntersectionObserver === "undefined") return;
    const io = new IntersectionObserver(([entry]) => setOnScreen(entry.isIntersecting));
    io.observe(el);
    const onVisibility = () => setTabVisible(document.visibilityState === "visible");
    document.addEventListener("visibilitychange", onVisibility);
    return () => {
      io.disconnect();
      document.removeEventListener("visibilitychange", onVisibility);
    };
  }, []);

  const running = motion && !paused && onScreen && tabVisible;

  useEffect(() => {
    const el = wallRef.current;
    if (!el || !running) return;

    const pointerHost = sectionRef?.current ?? el;
    const finePointer =
      typeof window.matchMedia === "function" && window.matchMedia("(pointer: fine)").matches;

    let isDesktop = window.innerWidth >= DESKTOP_BP;
    let rect = el.getBoundingClientRect();
    let geo = getGeometry(el, errorTextRef.current, isDesktop);
    let curX = geo.restX;
    let curY = geo.restY;
    let pointerActive = false;
    let pointerX = geo.restX;
    let pointerY = geo.restY;
    let driftStart = performance.now();
    let rafId = 0;

    const refreshBounds = () => {
      isDesktop = window.innerWidth >= DESKTOP_BP;
      rect = el.getBoundingClientRect();
      geo = getGeometry(el, errorTextRef.current, isDesktop);
    };

    const onPointerMove = (e: PointerEvent) => {
      if (!finePointer || e.pointerType === "touch") return;
      rect = el.getBoundingClientRect();
      const x = e.clientX - rect.left;
      const y = e.clientY - rect.top;
      if (x >= 0 && x <= rect.width && y >= 0 && y <= rect.height) {
        pointerActive = true;
        pointerX = clamp(x, geo.minX, geo.maxX);
        pointerY = clamp(y, geo.minY, geo.maxY);
      }
    };

    const onPointerLeave = () => {
      pointerActive = false;
      driftStart = performance.now();
    };

    if (finePointer) {
      pointerHost.addEventListener("pointermove", onPointerMove, { passive: true });
      pointerHost.addEventListener("pointerleave", onPointerLeave);
    }
    window.addEventListener("resize", refreshBounds, { passive: true });

    const step = (now: number) => {
      let targetX = geo.restX;
      let targetY = geo.restY;

      if (pointerActive) {
        targetX = pointerX;
        targetY = pointerY;
      } else {
        const elapsed = (now - driftStart) % DRIFT_CYCLE_MS;
        const dx = isDesktop ? 76 : 44;
        const dy = isDesktop ? 78 : 34;
        const p0 = { x: geo.restX, y: geo.restY };
        const p1 = {
          x: clamp(geo.restX + dx, geo.minX, geo.maxX),
          y: clamp(geo.restY - dy, geo.minY, geo.maxY),
        };
        const p2 = {
          x: clamp(geo.restX - dx * 0.7, geo.minX, geo.maxX),
          y: clamp(geo.restY + dy * 0.85, geo.minY, geo.maxY),
        };

        if (elapsed <= REST_MS) {
          targetX = p0.x;
          targetY = p0.y;
        } else {
          const moveWindow = (DRIFT_CYCLE_MS - REST_MS) / 3;
          const tMove = elapsed - REST_MS;
          if (tMove < moveWindow) {
            const k = easeInOut(tMove / moveWindow);
            targetX = p0.x + (p1.x - p0.x) * k;
            targetY = p0.y + (p1.y - p0.y) * k;
          } else if (tMove < moveWindow * 2) {
            const k = easeInOut((tMove - moveWindow) / moveWindow);
            targetX = p1.x + (p2.x - p1.x) * k;
            targetY = p1.y + (p2.y - p1.y) * k;
          } else {
            const k = easeInOut((tMove - moveWindow * 2) / moveWindow);
            targetX = p2.x + (p0.x - p2.x) * k;
            targetY = p2.y + (p0.y - p2.y) * k;
          }
        }
      }

      curX += (targetX - curX) * LERP;
      curY += (targetY - curY) * LERP;

      el.style.setProperty("--lens-x", `${curX.toFixed(1)}px`);
      el.style.setProperty("--lens-y", `${curY.toFixed(1)}px`);

      const onErrorRows = Math.abs(curY - geo.errorCenterY) <= ROW_HEIGHT * 2.1;
      el.dataset.found = onErrorRows ? "true" : "false";

      rafId = window.requestAnimationFrame(step);
    };

    rafId = window.requestAnimationFrame(step);

    return () => {
      window.cancelAnimationFrame(rafId);
      window.removeEventListener("resize", refreshBounds);
      if (finePointer) {
        pointerHost.removeEventListener("pointermove", onPointerMove);
        pointerHost.removeEventListener("pointerleave", onPointerLeave);
      }
    };
  }, [running, sectionRef]);

  return (
    <div ref={wallRef} className={styles.wall} data-found="true">
      <div className={styles.stage} aria-hidden="true">
        <div className={`${styles.layer} ${styles.base}`}>
          <LogRows focus={false} errorTextRef={errorTextRef} />
        </div>
        <div className={`${styles.layer} ${styles.focus}`}>
          <LogRows focus={true} />
        </div>
        <div className={styles.ring}>
          <span className={styles.tag}>{t("found")}</span>
          <span className={styles.handle} />
        </div>
      </div>

      {motion && (
        <div className={styles.controls}>
          <span className={styles.hint}>{t("hint")}</span>
          <button
            type="button"
            className="btn btn-sm btn-icon min-h-[44px] min-w-[44px] sm:min-h-0 sm:min-w-0"
            aria-label={paused ? t("play") : t("pause")}
            aria-pressed={paused}
            onClick={() => setPaused((p) => !p)}
          >
            {paused ? (
              <Play size={14} aria-hidden="true" />
            ) : (
              <Pause size={14} aria-hidden="true" />
            )}
          </button>
        </div>
      )}
    </div>
  );
}
