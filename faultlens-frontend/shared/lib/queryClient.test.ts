import { MutationObserver, QueryObserver } from "@tanstack/react-query";
import { CanceledError } from "axios";
import { afterEach, describe, expect, it, vi } from "vitest";
import { setActiveProjectId } from "@/shared/api/client";
import { createQueryClient } from "./queryClient";

/** A mutation that fails once, then succeeds on its retry. */
function flakyWrite() {
  let calls = 0;
  const write = vi.fn(async () => {
    calls += 1;
    if (calls === 1) throw new Error("network");
    return "saved";
  });
  return write;
}

describe("createQueryClient", () => {
  afterEach(() => {
    setActiveProjectId(null);
    vi.useRealTimers();
  });

  it("cancels the retry of a project's mutation once the user moved to another project", async () => {
    vi.useFakeTimers();
    setActiveProjectId(101);
    const client = createQueryClient(101);
    const write = flakyWrite();
    const observer = new MutationObserver(client, {
      mutationFn: write,
      retry: 1,
      retryDelay: 1_000,
    });

    const settled = observer.mutate().then(
      () => "resolved",
      (error: { code?: string }) => error.code,
    );
    await vi.advanceTimersByTimeAsync(0);
    expect(write).toHaveBeenCalledTimes(1); // the first attempt went out for project 101

    setActiveProjectId(202); // the user switches while the retry waits
    await vi.advanceTimersByTimeAsync(1_000);

    expect(await settled).toBe("ERR_CANCELED");
    expect(write).toHaveBeenCalledTimes(1); // the retry never reached the network
  });

  it("retries normally while the project is still active", async () => {
    vi.useFakeTimers();
    setActiveProjectId(101);
    const client = createQueryClient(101);
    const write = flakyWrite();
    const observer = new MutationObserver(client, {
      mutationFn: write,
      retry: 1,
      retryDelay: 1_000,
    });

    const settled = observer.mutate();
    await vi.advanceTimersByTimeAsync(1_000);

    await expect(settled).resolves.toBe("saved");
    expect(write).toHaveBeenCalledTimes(2);
  });

  it("does not fetch a project's query for another project", async () => {
    setActiveProjectId(202);
    const client = createQueryClient(101);
    const queryFn = vi.fn(async () => "rows");
    const observer = new QueryObserver(client, { queryKey: ["sources"], queryFn, retry: false });

    const result = await observer.refetch();

    expect(result.isError).toBe(true);
    expect(queryFn).not.toHaveBeenCalled();
  });

  it("leaves a client without a project (account pages) unbound", async () => {
    setActiveProjectId(null);
    const client = createQueryClient();
    const queryFn = vi.fn(async () => "rows");
    const observer = new QueryObserver(client, { queryKey: ["users"], queryFn, retry: false });

    const result = await observer.refetch();

    expect(result.data).toBe("rows");
  });

  describe("error callbacks of mutations", () => {
    it("are not called for the retry cancelled by a project switch (no error toast in the new project)", async () => {
      vi.useFakeTimers();
      setActiveProjectId(101);
      const client = createQueryClient(101);
      const onError = vi.fn();
      const observer = new MutationObserver<unknown, Error, void>(client, {
        mutationFn: flakyWrite(),
        retry: 1,
        retryDelay: 1_000,
        onError,
      });

      const settled = observer.mutate().catch(() => "rejected");
      await vi.advanceTimersByTimeAsync(0);
      setActiveProjectId(202);
      await vi.advanceTimersByTimeAsync(1_000);

      expect(await settled).toBe("rejected");
      expect(onError).not.toHaveBeenCalled();
    });

    it("are called for a real failure", async () => {
      setActiveProjectId(101);
      const client = createQueryClient(101);
      const onError = vi.fn();
      const observer = new MutationObserver<unknown, Error, void>(client, {
        mutationFn: async () => {
          throw new Error("boom");
        },
        retry: false,
        onError,
      });

      await observer.mutate().catch(() => undefined);

      expect(onError).toHaveBeenCalledTimes(1);
    });

    it("are skipped for a cancelled request on a client without a project too", async () => {
      const client = createQueryClient();
      const onError = vi.fn();
      const observer = new MutationObserver<unknown, Error, void>(client, {
        mutationFn: () => Promise.reject(new CanceledError("cancelled")),
        retry: false,
        onError,
      });

      await observer.mutate().catch(() => undefined);

      expect(onError).not.toHaveBeenCalled();
    });
  });

  describe("default mutation retry policy", () => {
    it("does not retry 4xx mutation errors by default", async () => {
      const client = createQueryClient();
      const write = vi.fn(async () => {
        throw { response: { status: 409, data: { error: { code: "CONCURRENT_CHANGE" } } } };
      });
      const observer = new MutationObserver(client, { mutationFn: write });

      await expect(observer.mutate()).rejects.toMatchObject({ response: { status: 409 } });
      expect(write).toHaveBeenCalledTimes(1);
    });

    it("does not retry network or 5xx mutation errors by default (mutations are non-idempotent)", async () => {
      const client = createQueryClient();
      const write = vi.fn(async () => {
        throw new Error("Network Error");
      });
      const observer = new MutationObserver(client, { mutationFn: write });

      await expect(observer.mutate()).rejects.toThrow("Network Error");
      expect(write).toHaveBeenCalledTimes(1);
    });
  });
});
