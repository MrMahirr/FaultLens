"use client";

import { useId, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { AlertTriangle, Trash2 } from "lucide-react";
import { Modal } from "@/shared/components/ui/Modal";
import { Button } from "@/shared/components/ui/Button";
import { Input } from "@/shared/components/ui/Input";
import { getApiErrorStatus } from "@/shared/api/errors";
import { useDateFormat } from "@/shared/hooks/useDateFormat";
import { useUserId } from "@/features/auth/hooks/useUserId";
import {
  leaveInaccessibleWorkspace,
  useDeleteWorkspaceMutation,
} from "../api/useWorkspaceMutations";
import { useWorkspaceRestoreDays } from "../hooks/useWorkspaceRestoreDays";
import { workspaceErrorCode, workspaceErrorMessage } from "../lib/errors";
import { useWorkspaceQueryClient } from "../providers/ProjectProvider";
import type { Workspace } from "../types/workspace.types";

interface DeleteWorkspaceDialogProps {
  workspace: Workspace;
  isOpen: boolean;
  /** Timestamp (`Date.now()`) captured in the open handler so the purge preview reflects when the dialog opened. */
  openedAt?: number | null;
  onClose: () => void;
}

const DAY_MS = 24 * 60 * 60 * 1000;

/**
 * Confirmation modal for soft-deleting a company workspace (P11 / 23):
 * - `role="alertdialog"`, focus starts on Cancel, solid danger submit button.
 * - Requires typing the exact workspace name (case-sensitive, trimmed).
 * - Explains immediate access stop, configurable restore window with exact date, permanent deletion
 *   afterwards, and that sources remain disabled after restore.
 */
export function DeleteWorkspaceDialog({
  workspace,
  isOpen,
  openedAt,
  onClose,
}: DeleteWorkspaceDialogProps) {
  const t = useTranslations("workspaces.deleteWorkspace");
  const tCommon = useTranslations("common");
  const dates = useDateFormat();
  const router = useRouter();
  const userId = useUserId();
  const queryClient = useWorkspaceQueryClient();
  const restoreDays = useWorkspaceRestoreDays();
  const deleteWorkspace = useDeleteWorkspaceMutation();
  const cancelRef = useRef<HTMLButtonElement>(null);
  const inputId = useId();
  const hintId = useId();
  const effectsId = useId();
  const [typed, setTyped] = useState("");
  const [fieldError, setFieldError] = useState<string | null>(null);
  const [bannerError, setBannerError] = useState<string | null>(null);

  // Fallback clock value only when a caller opens the dialog without passing `openedAt`; render
  // itself stays pure and the parent captures `Date.now()` in the open click handler.
  const [fallbackOpenedAt] = useState(() => Date.now());
  const referenceTimestamp = openedAt ?? fallbackOpenedAt;
  const formattedPurgeDate = isOpen
    ? dates.date(new Date(referenceTimestamp + restoreDays * DAY_MS))
    : "";

  const confirmed = typed.trim() === workspace.name;

  const handleClose = () => {
    if (deleteWorkspace.isPending) return;
    setTyped("");
    setFieldError(null);
    setBannerError(null);
    onClose();
  };

  const handleDelete = async () => {
    if (!confirmed || deleteWorkspace.isPending) return;
    setFieldError(null);
    setBannerError(null);
    try {
      await deleteWorkspace.mutateAsync({ workspace, confirmName: typed.trim() });
      setTyped("");
      onClose();
    } catch (error) {
      const status = getApiErrorStatus(error);
      const code = workspaceErrorCode(error);
      const message = workspaceErrorMessage(
        error,
        {
          CONFIRMATION_MISMATCH: t("mismatch"),
          DEFAULT_WORKSPACE_PROTECTED: t("defaultProtected"),
          PERSONAL_WORKSPACE_PROTECTED: t("personalProtected"),
          WORKSPACE_NOT_FOUND: t("notFound"),
        },
        t("failed"),
      );
      if (code === "WORKSPACE_NOT_FOUND" || status === 404 || status === 403) {
        setTyped("");
        onClose();
        toast.error(message);
        await leaveInaccessibleWorkspace(queryClient, router, userId, workspace);
        return;
      }
      if (code === "CONFIRMATION_MISMATCH") {
        setFieldError(message);
      } else {
        setBannerError(message);
      }
    }
  };

  return (
    <Modal
      isOpen={isOpen}
      onClose={handleClose}
      title={t("title", { name: workspace.name })}
      description={t("consequence")}
      describedBy={effectsId}
      size="md"
      role="alertdialog"
      initialFocus={cancelRef}
      showCloseButton={false}
      footer={
        <>
          <Button
            ref={cancelRef}
            variant="secondary"
            onClick={handleClose}
            disabled={deleteWorkspace.isPending}
          >
            {tCommon("cancel")}
          </Button>
          <Button
            variant="danger"
            solid
            disabled={!confirmed}
            aria-describedby={confirmed ? undefined : hintId}
            loading={deleteWorkspace.isPending}
            icon={<Trash2 size={14} aria-hidden="true" />}
            onClick={() => void handleDelete()}
          >
            {t("confirm")}
          </Button>
        </>
      }
    >
      <form
        noValidate
        className="stack gap-4"
        onSubmit={(e) => {
          e.preventDefault();
          void handleDelete();
        }}
      >
        <ul id={effectsId} className="small t2 stack gap-1.5 list-disc pl-5">
          <li>{t("effectAccess")}</li>
          <li>
            {t("effectRestoreWindow", {
              days: restoreDays,
              date: formattedPurgeDate,
            })}
          </li>
          <li>{t("effectSourcesDisabled")}</li>
        </ul>

        <p id={hintId} className="sr">
          {t("typeNameHint")}
        </p>

        <Input
          id={inputId}
          label={t("typeName", { name: workspace.name })}
          placeholder={workspace.name}
          value={typed}
          onChange={(e) => {
            setTyped(e.target.value);
            if (fieldError) setFieldError(null);
          }}
          error={fieldError ?? undefined}
          autoComplete="off"
          spellCheck={false}
        />

        {bannerError && (
          <div className="banner c-crit" role="alert">
            <AlertTriangle size={14} aria-hidden="true" />
            <p className="xs">{bannerError}</p>
          </div>
        )}
      </form>
    </Modal>
  );
}
