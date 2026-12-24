import { describe, expect, it } from "vitest";
import nextConfig from "./next.config";

describe("next.config headers", () => {
  it("marks versioned help media as immutable only when the v query is present", async () => {
    const rules = await nextConfig.headers?.();
    expect(rules).toBeDefined();

    const helpRule = rules?.find((rule) => rule.source === "/help/:path*");
    expect(helpRule).toEqual({
      source: "/help/:path*",
      has: [{ type: "query", key: "v" }],
      headers: [
        {
          key: "Cache-Control",
          value: "public, max-age=31536000, immutable",
        },
      ],
    });
  });
});
