"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";
import type { UseFormSetError } from "react-hook-form";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { getApiErrorCode, getApiErrorSuggestion } from "@/shared/api/errors";
import { useValidationMessage } from "@/shared/hooks/useValidationMessage";
import { useUpdateProfileMutation } from "@/features/auth/api/useProfile";
import type { ProfileResponse } from "@/features/auth/api/authApi";
import { useUpdateProjectMutation, useUpdateWorkspaceMutation } from "../api/useWorkspaceMutations";
import { buildProjectPath } from "../hooks/projectPath";
import { isSlugErrorCode, workspaceErrorCode, workspaceErrorMessage } from "../lib/errors";
import type { Workspace, WorkspaceProject } from "../types/workspace.types";

export interface OnboardingFormValues {
  username: string;
  workspaceName: string;
  workspaceSlug: string;
  projectName: string;
  projectSlug: string;
}

interface UseOnboardingSaveOptions {
  workspace: Workspace;
  project: WorkspaceProject;
  profile?: ProfileResponse;
  setError: UseFormSetError<OnboardingFormValues>;
}

/**
 * Coordinates sequential profile, workspace, and project updates for onboarding.
 *
 * Tracks the latest persisted baseline so a retry after partial success (e.g. workspace saved,
 * project slug taken) skips already-persisted steps.
 */
export function useOnboardingSave({
  workspace,
  project,
  profile,
  setError,
}: UseOnboardingSaveOptions) {
  const t = useTranslations("workspaces.onboarding");
  const tForm = useTranslations("workspaces.form");
  const v = useValidationMessage();
  const router = useRouter();

  const updateProfile = useUpdateProfileMutation();
  const updateWorkspace = useUpdateWorkspaceMutation({ silent: true });
  const updateProject = useUpdateProjectMutation({ silent: true });

  const [workspaceSuggestion, setWorkspaceSuggestion] = useState<string | undefined>();
  const [projectSuggestion, setProjectSuggestion] = useState<string | undefined>();
  const [bannerError, setBannerError] = useState<string | null>(null);

  const [baseline, setBaseline] = useState({
    username: profile?.username ?? "",
    workspaceName: workspace.name,
    workspaceSlug: workspace.slug,
    projectName: project.name,
    projectSlug: project.slug,
  });

  const handleSlugError = (
    field: "workspaceSlug" | "projectSlug",
    slug: string,
    error: unknown,
    setSuggestion: (value: string | undefined) => void,
  ): boolean => {
    const code = workspaceErrorCode(error);
    if (!isSlugErrorCode(code)) return false;

    setError(
      field,
      {
        type: "server",
        message: workspaceErrorMessage(
          error,
          {
            SLUG_TAKEN: tForm("errors.slugTaken", { slug }),
            INVALID_SLUG: v("slugInvalid"),
            RESERVED_SLUG: v("slugReserved"),
          },
          t("errors.generic"),
        ),
      },
      { shouldFocus: true },
    );
    setSuggestion(getApiErrorSuggestion(error));
    return true;
  };

  const skip = () => {
    router.replace(buildProjectPath(baseline.workspaceSlug, baseline.projectSlug, "/dashboard"));
  };

  const save = async (values: OnboardingFormValues) => {
    setBannerError(null);
    setWorkspaceSuggestion(undefined);
    setProjectSuggestion(undefined);

    const saved = { ...baseline };
    let changedAnything = false;

    // 1. Update username (keeping existing verified e-mail untouched so no password is required).
    if (profile && values.username !== saved.username) {
      try {
        const updatedProfile = await updateProfile.mutateAsync({
          username: values.username,
          email: profile.email ?? undefined,
        });
        saved.username = updatedProfile.username;
        setBaseline({ ...saved });
        changedAnything = true;
      } catch (error) {
        const code = getApiErrorCode(error);
        if (code === "USERNAME_TAKEN") {
          setError(
            "username",
            { type: "server", message: t("errors.usernameTaken") },
            { shouldFocus: true },
          );
          return;
        }
        if (code === "RESERVED_USERNAME") {
          setError(
            "username",
            { type: "server", message: t("errors.reservedUsername") },
            { shouldFocus: true },
          );
          return;
        }
        setBannerError(workspaceErrorMessage(error, {}, t("errors.generic")));
        return;
      }
    }

    // 2. Update workspace name / slug if changed.
    const nextWsName = values.workspaceName.trim();
    const nextWsSlug = values.workspaceSlug.trim();
    if (nextWsName !== saved.workspaceName || nextWsSlug !== saved.workspaceSlug) {
      try {
        const savedWorkspace = await updateWorkspace.mutateAsync({
          id: workspace.id,
          input: {
            ...(nextWsName !== saved.workspaceName && { name: nextWsName }),
            ...(nextWsSlug !== saved.workspaceSlug && { slug: nextWsSlug }),
          },
        });
        saved.workspaceName = savedWorkspace.name;
        saved.workspaceSlug = savedWorkspace.slug;
        setBaseline({ ...saved });
        changedAnything = true;
      } catch (error) {
        if (!handleSlugError("workspaceSlug", nextWsSlug, error, setWorkspaceSuggestion)) {
          setBannerError(workspaceErrorMessage(error, {}, t("errors.generic")));
        }
        return;
      }
    }

    // 3. Update first project name / slug if changed.
    const nextProjectName = values.projectName.trim();
    const nextProjectSlug = values.projectSlug.trim();
    if (nextProjectName !== saved.projectName || nextProjectSlug !== saved.projectSlug) {
      try {
        const savedProject = await updateProject.mutateAsync({
          id: project.id,
          input: {
            ...(nextProjectName !== saved.projectName && { name: nextProjectName }),
            ...(nextProjectSlug !== saved.projectSlug && { slug: nextProjectSlug }),
          },
        });
        saved.projectName = savedProject.name;
        saved.projectSlug = savedProject.slug;
        setBaseline({ ...saved });
        changedAnything = true;
      } catch (error) {
        if (!handleSlugError("projectSlug", nextProjectSlug, error, setProjectSuggestion)) {
          setBannerError(workspaceErrorMessage(error, {}, t("errors.generic")));
        }
        return;
      }
    }

    if (changedAnything) {
      toast.success(t("savedToast"));
    }

    router.replace(buildProjectPath(saved.workspaceSlug, saved.projectSlug, "/dashboard"));
  };

  return {
    save,
    skip,
    bannerError,
    workspaceSuggestion,
    projectSuggestion,
    clearWorkspaceSuggestion: () => setWorkspaceSuggestion(undefined),
    clearProjectSuggestion: () => setProjectSuggestion(undefined),
  };
}
