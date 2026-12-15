import { useMutation, useQueryClient } from "@tanstack/react-query";
import toast from "react-hot-toast";
import { useTranslations } from "next-intl";
import { SourceApi } from "./sourceApi";
import { sourceKeys } from "./useSourceQuery";
import type { ConnectionTestResponse, LogSourceDto } from "@/features/sources/types/source.types";
import { getApiErrorMessage } from "@/shared/api/errors";

export const useTestConnectionMutation = () => {
  const t = useTranslations("sources.toast");
  return useMutation<
    ConnectionTestResponse,
    Error,
    { id: number; override?: Partial<LogSourceDto> }
  >({
    gcTime: 0,
    mutationFn: async ({ id, override }) => {
      try {
        return await SourceApi.testConnection(id, override);
      } catch (error) {
        throw new Error(getApiErrorMessage(error, t("connectFailed")));
      }
    },
  });
};

export const useCreateSourceMutation = () => {
  const queryClient = useQueryClient();
  return useMutation({
    gcTime: 0,
    mutationFn: (data: Partial<LogSourceDto>) => SourceApi.createSource(data),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: sourceKeys.list() });
    },
  });
};

export const useUpdateSourceMutation = () => {
  const queryClient = useQueryClient();
  return useMutation({
    gcTime: 0,
    mutationFn: ({ id, data }: { id: number; data: Partial<LogSourceDto> }) =>
      SourceApi.updateSource(id, data),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: sourceKeys.list() });
    },
  });
};

export const useTestConfigMutation = () => {
  const t = useTranslations("sources.toast");
  return useMutation<ConnectionTestResponse, Error, Partial<LogSourceDto>>({
    gcTime: 0,
    mutationFn: async (data) => {
      try {
        return await SourceApi.testConfig(data);
      } catch (error) {
        throw new Error(getApiErrorMessage(error, t("connectFailed")));
      }
    },
  });
};

export const useToggleSourceMutation = () => {
  const queryClient = useQueryClient();
  const t = useTranslations("sources.toast");
  return useMutation({
    mutationFn: ({ id, enabled }: { id: number; enabled: boolean }) =>
      SourceApi.setEnabled(id, enabled),
    onSuccess: (_data, { enabled }) => {
      queryClient.invalidateQueries({ queryKey: sourceKeys.list() });
      toast.success(enabled ? t("enabled") : t("disabled"));
    },
    onError: (error) => toast.error(getApiErrorMessage(error, t("updateFailed"))),
  });
};

export const useDeleteSourceMutation = () => {
  const queryClient = useQueryClient();
  const t = useTranslations("sources.toast");
  return useMutation({
    mutationFn: (id: number) => SourceApi.deleteSource(id),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: sourceKeys.list() });
      toast.success(t("deleted"));
    },
    onError: (error) => toast.error(getApiErrorMessage(error, t("deleteFailed"))),
  });
};
