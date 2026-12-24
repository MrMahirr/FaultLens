"use client";

import { useTranslations } from "next-intl";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { cn } from "@/shared/lib/utils";
import { useActiveStep } from "../../hooks/useActiveStep";
import { CauseScene } from "./CauseScene";
import { DeployScene } from "./DeployScene";
import { GroupScene } from "./GroupScene";
import { LinesScene } from "./LinesScene";
import { NotifyScene } from "./NotifyScene";
import { STORY_STEPS, type StoryStepKey } from "./storyData";
import { StoryStep } from "./StoryStep";
import styles from "./IncidentStory.module.css";

function renderScene(key: StoryStepKey, time: string) {
  switch (key) {
    case "lines":
      return <LinesScene time={time} />;
    case "group":
      return <GroupScene time={time} />;
    case "deploy":
      return <DeployScene time={time} />;
    case "cause":
      return <CauseScene time={time} />;
    case "notify":
      return <NotifyScene time={time} />;
  }
}

/**
 * Five-step walkthrough following a single payment-svc incident from raw log flood
 * to a notified teammate, with a sticky stage on desktop and inline scenes on mobile.
 */
export function IncidentStory() {
  const t = useTranslations("landing.story");
  const motionAllowed = useMotionAllowed();
  const { activeIndex, registerStep } = useActiveStep(STORY_STEPS.length);

  return (
    <section
      id="story"
      className="mx-auto max-w-[1200px] scroll-mt-20 px-5 py-[clamp(72px,10vw,136px)] sm:px-8"
    >
      <div className="mb-12 flex max-w-[60ch] flex-col gap-4 lg:mb-16">
        <h2 className={cn(styles.displayHeading, styles.sectionTitle, "m-0 text-[var(--fg)]")}>
          {t("title")}
        </h2>
        <p className="m-0 text-[16px] leading-[1.6] text-[var(--fg-2)] sm:text-[17px]">
          {t("lead")}
        </p>
      </div>

      <div className="grid grid-cols-1 gap-10 lg:grid-cols-12 lg:items-start lg:gap-12">
        <ol className="m-0 flex min-w-0 list-none flex-col gap-12 p-0 lg:col-span-5 lg:gap-0">
          {STORY_STEPS.map((step, index) => (
            <StoryStep
              key={step.key}
              title={t(`${step.key}.title`)}
              body={t(`${step.key}.body`)}
              isActive={index === activeIndex}
              motionAllowed={motionAllowed}
              stepRef={(node) => registerStep(index, node)}
              inlineScene={renderScene(step.key, step.time)}
            />
          ))}
        </ol>

        <div className={cn(styles.stickyStage, "min-w-0 lg:col-span-7")} aria-hidden="true">
          {STORY_STEPS.map((step, index) => {
            const isActive = index === activeIndex;
            return (
              <div
                key={step.key}
                data-scene={step.key}
                data-active={isActive ? "true" : "false"}
                className={cn(
                  styles.sceneLayer,
                  motionAllowed ? styles.sceneLayerAnimated : styles.sceneLayerInstant,
                  isActive && styles.sceneLayerActive,
                )}
              >
                {renderScene(step.key, step.time)}
              </div>
            );
          })}
        </div>
      </div>
    </section>
  );
}
