import { useTranslations } from "next-intl";
import { FaqSection } from "./FaqSection";
import { IncidentStory } from "./story/IncidentStory";
import { LandingClosing } from "./LandingClosing";
import { LandingFooter } from "./LandingFooter";
import { LandingHeader } from "./LandingHeader";
import { LandingHero } from "./LandingHero";
import { LandingNotice } from "./LandingNotice";
import { SecuritySection } from "./SecuritySection";
import { SourcesSection } from "./SourcesSection";

/**
 * Public landing page built around the FaultLens metaphor: a raw log wall with a moving lens,
 * followed by one incident from raw lines to a notified team, sources, security, themes, FAQ
 * and a closing call to action.
 */
export function LandingPage() {
  const t = useTranslations("landing");

  return (
    <div id="top" className="min-h-screen" style={{ background: "var(--bg)", color: "var(--fg)" }}>
      <a
        href="#main"
        className="btn btn-sm sr-only focus:not-sr-only focus:fixed focus:left-4 focus:top-3 focus:z-50"
      >
        {t("nav.skip")}
      </a>

      <LandingHeader />

      <main id="main">
        <LandingNotice />
        <LandingHero />
        <IncidentStory />
        <SourcesSection />
        <SecuritySection />
        <FaqSection />
        <LandingClosing />
      </main>

      <LandingFooter />
    </div>
  );
}
