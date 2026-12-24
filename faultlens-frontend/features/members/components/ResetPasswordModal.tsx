"use client";

import { useState } from "react";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { Button } from "@/shared/components/ui/Button";
import { Modal } from "@/shared/components/ui/Modal";
import { useResetMemberPasswordMutation } from "../api/useMembers";
import { generateTemporaryPassword } from "../lib/temporaryPassword";
import type { WorkspaceMember } from "../types/member.types";
import { MemberErrorBanner } from "./MemberErrorBanner";
import { TemporaryPasswordReveal } from "./TemporaryPasswordReveal";

interface ResetPasswordModalProps {
  workspaceId: number;
  /** The staff account to reset; null keeps the dialog closed. */
  member: WorkspaceMember | null;
  onClose: () => void;
}

/**
 * Resets the password of a staff account to a new temporary one, made in the browser and shown once
 * (see TemporaryPasswordReveal). Only accounts the workspace manages can be reset.
 */
export function ResetPasswordModal({ workspaceId, member, onClose }: ResetPasswordModalProps) {
  const t = useTranslations("members.resetPassword");
  const tPassword = useTranslations("members.password");
  const tToast = useTranslations("members.toast");
  const tCommon = useTranslations("common");
  const reset = useResetMemberPasswordMutation();
  const [password, setPassword] = useState<string | null>(null);
  const [failure, setFailure] = useState<unknown>(null);

  const close = () => {
    setPassword(null);
    setFailure(null);
    reset.reset();
    onClose();
  };

  const submit = () => {
    if (!member) return;
    const temporaryPassword = generateTemporaryPassword();
    setFailure(null);
    reset.mutate(
      { workspaceId, userId: member.userId, input: { temporaryPassword } },
      {
        onSuccess: () => {
          setPassword(temporaryPassword);
          reset.reset();
          toast.success(tToast("passwordReset"));
        },
        onError: (error) => {
          // The variables carried the password: keep the failure here, not in the mutation.
          reset.reset();
          setFailure(error);
        },
      },
    );
  };

  const name = member?.username ?? "";

  return (
    <Modal
      isOpen={member !== null}
      onClose={reset.isPending ? () => {} : close}
      title={password ? tPassword("resetReadyTitle", { name }) : t("title", { name })}
      description={password ? undefined : t("description")}
      size="md"
      showCloseButton={password === null}
      closeOnBackdrop={password === null}
      closeOnEsc={password === null}
      footer={
        password ? undefined : (
          <>
            <Button variant="secondary" onClick={close} disabled={reset.isPending}>
              {tCommon("cancel")}
            </Button>
            <Button variant="primary" loading={reset.isPending} onClick={submit}>
              {t("submit")}
            </Button>
          </>
        )
      }
    >
      {password ? (
        <TemporaryPasswordReveal username={name} password={password} onDone={close} />
      ) : (
        <MemberErrorBanner error={failure} onRetry={submit} />
      )}
    </Modal>
  );
}
