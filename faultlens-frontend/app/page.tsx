import type { CSSProperties } from "react";
import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";
import { LandingPage } from "@/features/landing/components/LandingPage";
import { displayFontVariables } from "./fonts/display";

const DISPLAY_FONT_STYLE = {
  "--font-gabarito": "var(--font-gabarito-ext), var(--font-gabarito-latin)",
} as CSSProperties;

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("landing.meta");
  return { title: t("title") };
}

/** Public landing page. proxy.ts sends visitors with a live session on to /dashboard. */
export default function RootPage() {
  return (
    <div className={displayFontVariables} style={DISPLAY_FONT_STYLE}>
      <LandingPage />
    </div>
  );
}
