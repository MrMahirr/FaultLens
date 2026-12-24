import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { getApiErrorCode, getApiErrorDetails, getApiErrorMessage } from "@/shared/api/errors";
import type { Role } from "@/features/auth/hooks/useCan";
import type { CreateUserInput } from "../types/user.types";
import { UserApi } from "./userApi";

/** The one message the mutations build themselves. */
type SoleOwnerMessage = (key: "soleOwner", values: { workspaces: string }) => string;

export const userKeys = { all: ["users"] as const };

export const useUsersQuery = () => useQuery({ queryKey: userKeys.all, queryFn: UserApi.list });

type ToastKey =
  | "created"
  | "createFailed"
  | "roleChanged"
  | "roleFailed"
  | "reset"
  | "resetFailed"
  | "deleted"
  | "deleteFailed"
  | "soleOwner"
  | "superOwnerProtected";

function useUserMutation<TVariables>(
  mutationFn: (variables: TVariables) => Promise<unknown>,
  successKey: ToastKey,
  errorKey: ToastKey,
  /** A message of its own for errors the generic one would say badly. */
  describe?: (error: unknown, say: SoleOwnerMessage) => string | undefined,
) {
  const queryClient = useQueryClient();
  const t = useTranslations("settings.users.toast");
  const say = t as unknown as SoleOwnerMessage;
  return useMutation({
    mutationFn,
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: userKeys.all });
      toast.success(t(successKey));
    },
    onError: (error) => {
      // The account of a super owner is changed, reset or deleted by no one else (403).
      const own =
        getApiErrorCode(error) === "SUPER_OWNER_PROTECTED"
          ? t("superOwnerProtected")
          : describe?.(error, say);
      if (own) toast.error(own, { duration: 8000 });
      else toast.error(getApiErrorMessage(error, t(errorKey)));
    },
  });
}

export const useCreateUserMutation = () =>
  useUserMutation((input: CreateUserInput) => UserApi.create(input), "created", "createFailed");

export const useChangeRoleMutation = () =>
  useUserMutation(
    ({ id, role }: { id: number; role: Role }) => UserApi.changeRole(id, role),
    "roleChanged",
    "roleFailed",
  );

export const useResetPasswordMutation = () =>
  useUserMutation(
    ({ id, password }: { id: number; password: string }) => UserApi.resetPassword(id, password),
    "reset",
    "resetFailed",
  );

export const useDeleteUserMutation = () =>
  useUserMutation(
    (id: number) => UserApi.remove(id),
    "deleted",
    "deleteFailed",
    // Deleting the only owner of a workspace is refused; say which workspaces to hand over.
    (error, t) =>
      getApiErrorCode(error) === "SOLE_OWNER"
        ? t("soleOwner", { workspaces: getApiErrorDetails(error).join(", ") })
        : undefined,
  );
