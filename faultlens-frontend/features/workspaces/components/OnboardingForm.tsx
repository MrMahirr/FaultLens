"use client";

import { useEffect } from "react";
import { useRouter } from "next/navigation";
import { useForm, useWatch } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { z } from "zod";
import { useTranslations } from "next-intl";
import { motion } from "framer-motion";
import { AlertTriangle, ArrowRight, FolderKanban, User } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { Skeleton } from "@/shared/components/ui/Skeleton";
import { ErrorState } from "@/shared/components/feedback/ErrorState";
import { useValidationMessage } from "@/shared/hooks/useValidationMessage";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { AuthHeading } from "@/features/auth/components/AuthHeading";
import { useProfileQuery } from "@/features/auth/api/useProfile";
import type { ProfileResponse } from "@/features/auth/api/authApi";
import { RESERVED_USERNAMES, USERNAME_PATTERN } from "@/features/auth/lib/validation";
import { useWorkspacesQuery } from "../api/useWorkspacesQuery";
import { useOnboardingSave, type OnboardingFormValues } from "../hooks/useOnboardingSave";
import { namedSlugSchema } from "../lib/schemas";
import type { Workspace, WorkspaceProject } from "../types/workspace.types";
import { NamedSlugFields } from "./NamedSlugFields";
import { OnboardingUsernameSection } from "./OnboardingUsernameSection";

/* ── Validation Schema ─────────────────────────────────────── */

const slugFieldSchema = namedSlugSchema.shape.slug;
const nameFieldSchema = namedSlugSchema.shape.name;

function createOnboardingSchema(includeUsername: boolean) {
  return z.object({
    username: includeUsername
      ? z
          .string()
          .trim()
          .min(1, "usernameRequired")
          .transform((val) => val.toLowerCase())
          .refine((val) => USERNAME_PATTERN.test(val), "usernameInvalid")
          .refine((val) => !RESERVED_USERNAMES.has(val), "usernameReserved")
      : z.string(),
    workspaceName: nameFieldSchema,
    workspaceSlug: slugFieldSchema,
    projectName: nameFieldSchema,
    projectSlug: slugFieldSchema,
  });
}

const TRANSITION = { duration: 0.2, ease: [0.2, 0, 0, 1] as const };

/**
 * Onboarding is only for a user whose workspaces are exactly one PERSONAL workspace they own
 * (with at least one project). Everyone else is routed straight to `/dashboard`.
 */
function getOnboardingTarget(workspaces: Workspace[]): {
  workspace: Workspace;
  project: WorkspaceProject;
} | null {
  if (workspaces.length !== 1) return null;
  const [workspace] = workspaces;
  if (workspace.type !== "PERSONAL" || workspace.role !== "OWNER") return null;
  const project = workspace.projects[0];
  if (!project) return null;
  return { workspace, project };
}

/* ── Inner Form (mounted once initial data is ready) ───────── */

interface OnboardingFieldsProps {
  workspace: Workspace;
  project: WorkspaceProject;
  profile?: ProfileResponse;
}

function OnboardingFields({ workspace, project, profile }: OnboardingFieldsProps) {
  const t = useTranslations("workspaces.onboarding");
  const v = useValidationMessage();
  const motionAllowed = useMotionAllowed();

  const includeUsername = Boolean(profile);

  const {
    register,
    control,
    getValues,
    setValue,
    setError,
    clearErrors,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm<OnboardingFormValues>({
    resolver: zodResolver(createOnboardingSchema(includeUsername)),
    defaultValues: {
      username: profile?.username ?? "",
      workspaceName: workspace.name,
      workspaceSlug: workspace.slug,
      projectName: project.name,
      projectSlug: project.slug,
    },
    mode: "onTouched",
  });

  const {
    save,
    skip,
    bannerError,
    workspaceSuggestion,
    projectSuggestion,
    clearWorkspaceSuggestion,
    clearProjectSuggestion,
  } = useOnboardingSave({ workspace, project, profile, setError });

  const workspaceSlug = useWatch({ control, name: "workspaceSlug" }) ?? workspace.slug;
  const trimmedWsSlug = workspaceSlug.trim() || "…";

  const formatFieldError = (fieldError?: { type?: string; message?: string }) => {
    if (!fieldError?.message) return undefined;
    return fieldError.type === "server" ? fieldError.message : v(fieldError.message);
  };

  return (
    <motion.div
      className="stack gap-6"
      initial={motionAllowed ? { opacity: 0, y: 6 } : false}
      animate={{ opacity: 1, y: 0 }}
      transition={motionAllowed ? TRANSITION : { duration: 0 }}
    >
      <div className="stack gap-1.5">
        <span className="eyebrow text-accent">{t("eyebrow")}</span>
        <AuthHeading>{t("title")}</AuthHeading>
        <p className="small t3">{t("subtitle")}</p>
      </div>

      <form onSubmit={handleSubmit(save)} className="stack gap-5" noValidate>
        {includeUsername && (
          <OnboardingUsernameSection
            register={register("username")}
            error={formatFieldError(errors.username)}
          />
        )}

        <NamedSlugFields
          control={control}
          register={register}
          getValues={getValues}
          setValue={setValue}
          clearErrors={clearErrors}
          nameField="workspaceName"
          slugField="workspaceSlug"
          initialName={workspace.name}
          nameLabel={t("workspaceName")}
          nameError={formatFieldError(errors.workspaceName)}
          nameRequired
          slugLabel={t("workspaceSlug")}
          slugHint={(slug) => t("workspaceSlugHint", { path: `/w/${slug}` })}
          slugError={formatFieldError(errors.workspaceSlug)}
          suggestion={workspaceSuggestion}
          onClearSuggestion={clearWorkspaceSuggestion}
          legend={
            <>
              <User size={12} aria-hidden="true" />
              {t("workspaceSection")}
            </>
          }
        />

        <NamedSlugFields
          control={control}
          register={register}
          getValues={getValues}
          setValue={setValue}
          clearErrors={clearErrors}
          nameField="projectName"
          slugField="projectSlug"
          initialName={project.name}
          nameLabel={t("projectName")}
          nameError={formatFieldError(errors.projectName)}
          nameRequired
          slugLabel={t("projectSlug")}
          slugHint={(slug) => t("projectSlugHint", { path: `/w/${trimmedWsSlug}/p/${slug}` })}
          slugError={formatFieldError(errors.projectSlug)}
          suggestion={projectSuggestion}
          onClearSuggestion={clearProjectSuggestion}
          legend={
            <>
              <FolderKanban size={12} aria-hidden="true" />
              {t("projectSection")}
            </>
          }
        />

        {bannerError && (
          <div className="banner c-crit" role="alert">
            <AlertTriangle size={14} aria-hidden="true" />
            <p>{bannerError}</p>
          </div>
        )}

        <div className="stack gap-2 pt-1">
          <Button
            type="submit"
            variant="primary"
            size="lg"
            fullWidth
            loading={isSubmitting}
            icon={<ArrowRight size={16} aria-hidden="true" />}
            iconPosition="right"
          >
            {isSubmitting ? t("saving") : t("save")}
          </Button>
          <Button
            type="button"
            variant="ghost"
            size="md"
            fullWidth
            disabled={isSubmitting}
            onClick={skip}
          >
            {t("skip")}
          </Button>
        </div>
      </form>
    </motion.div>
  );
}

/* ── Container (fetches workspaces + profile, guards eligibility) ── */

/**
 * First-run welcome step for newly created Google accounts (P11 / 16).
 * Only shown to users whose workspaces are exactly one PERSONAL workspace they own; everyone
 * else is redirected to `/dashboard`.
 */
export function OnboardingForm() {
  const t = useTranslations("workspaces.onboarding");
  const tWorkspaces = useTranslations("workspaces");
  const router = useRouter();
  const workspacesQuery = useWorkspacesQuery();
  const profileQuery = useProfileQuery();

  const target = workspacesQuery.isSuccess ? getOnboardingTarget(workspacesQuery.data) : null;
  const shouldRedirect = workspacesQuery.isSuccess && target === null;

  useEffect(() => {
    if (shouldRedirect) {
      router.replace("/dashboard");
    }
  }, [shouldRedirect, router]);

  if (workspacesQuery.isError) {
    return (
      <ErrorState
        title={tWorkspaces("loadErrorTitle")}
        description={tWorkspaces("loadErrorDescription")}
        onRetry={() => {
          void workspacesQuery.refetch();
          if (profileQuery.isError) void profileQuery.refetch();
        }}
      />
    );
  }

  if (workspacesQuery.isLoading || shouldRedirect || profileQuery.isLoading || !target) {
    return (
      <div className="stack gap-4" role="status">
        <span className="sr">{t("loading")}</span>
        <Skeleton className="h-4 w-24" />
        <Skeleton className="h-8 w-56" />
        <Skeleton className="h-4 w-72" />
        <Skeleton className="h-10 w-full mt-2" />
        <Skeleton className="h-10 w-full" />
        <Skeleton className="h-10 w-full" />
      </div>
    );
  }

  const profile = profileQuery.isError ? undefined : profileQuery.data;

  return (
    <OnboardingFields
      key={profile?.username ?? "none"}
      workspace={target.workspace}
      project={target.project}
      profile={profile}
    />
  );
}
