import { QueryClientProvider } from "@tanstack/react-query";
import { act } from "@testing-library/react";
import { beforeEach, describe, expect, it } from "vitest";
import { render } from "@/test/rtl";
import { createTestQueryClient, signInAs } from "@/test/utils";
import { workspaceKeys } from "@/features/workspaces/api/useWorkspacesQuery";
import { getLastUsedProject, setLastUsedProject } from "@/features/workspaces/hooks/lastProject";
import { getRecentProjects, pushRecentProject } from "@/features/workspaces/lib/recentProjects";
import { useAuthStore } from "../store/auth.store";
import { SessionCacheReset } from "./SessionCacheReset";

const LOCATION = { workspaceSlug: "acme", projectSlug: "api" };

function mount() {
  const client = createTestQueryClient();
  client.setQueryData(workspaceKeys.list("alice"), [{ slug: "acme" }]);
  setLastUsedProject(LOCATION);
  // Recents are keyed by the account id, which is the username in these fake tokens.
  pushRecentProject("alice", LOCATION);
  render(
    <QueryClientProvider client={client}>
      <SessionCacheReset />
    </QueryClientProvider>,
  );
  return client;
}

describe("SessionCacheReset", () => {
  beforeEach(() => {
    sessionStorage.clear();
    localStorage.clear();
    signInAs("ADMIN", "alice");
  });

  it("drops the previous user's workspaces and remembered project on logout", () => {
    const client = mount();

    act(() => useAuthStore.getState().logout());

    expect(client.getQueryData(workspaceKeys.list("alice"))).toBeUndefined();
    expect(getLastUsedProject()).toBeNull();
    expect(getRecentProjects("alice")).toEqual([]);
  });

  it("drops them when another user signs in without a logout in between", () => {
    const client = mount();

    act(() => signInAs("ADMIN", "bob"));

    expect(client.getQueryData(workspaceKeys.list("alice"))).toBeUndefined();
    expect(getLastUsedProject()).toBeNull();
  });

  it("keeps them when the same user's token is renewed", () => {
    const client = mount();

    act(() => signInAs("ADMIN", "alice"));

    expect(client.getQueryData(workspaceKeys.list("alice"))).toBeDefined();
    expect(getLastUsedProject()).toEqual(LOCATION);
    expect(getRecentProjects("alice")).toEqual([LOCATION]);
  });

  it("clears every recent list when the leaving user's token was already gone", () => {
    mount();
    pushRecentProject("someone-else", LOCATION);
    act(() => useAuthStore.setState({ token: null }));

    act(() => useAuthStore.setState({ user: null }));

    expect(getRecentProjects("alice")).toEqual([]);
    expect(getRecentProjects("someone-else")).toEqual([]);
  });
});
