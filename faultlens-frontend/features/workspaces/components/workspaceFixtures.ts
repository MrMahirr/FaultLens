/** Wire-format workspaces (snake_case does not matter here: no multi-word keys) for the tests. */
export const WORKSPACES_WIRE = [
  {
    id: 10,
    slug: "acme",
    name: "Acme Corp",
    type: "COMPANY",
    role: "OWNER",
    projects: [
      { id: 101, slug: "api", name: "API Service", role: "ADMIN" },
      { id: 102, slug: "web", name: "Web App", role: "ADMIN" },
    ],
  },
  {
    id: 20,
    slug: "beta",
    name: "Beta Labs",
    type: "COMPANY",
    role: "MEMBER",
    projects: [{ id: 201, slug: "mobile", name: "Mobile App", role: "VIEWER" }],
  },
];
