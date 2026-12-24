import { readdirSync, readFileSync } from "node:fs";
import { join, relative } from "node:path";
import { describe, expect, it } from "vitest";
import type { HelpTopicId } from "../types/help.types";
import { HELP_TOPICS } from "./topics";

const ROOT = process.cwd();
const HELP_DIR = join(ROOT, "features", "help");
const SOURCE_HELP_TOPIC_PATH = join(ROOT, "features", "sources", "lib", "sourceHelpTopic.ts");

const HELP_BUTTON_RE = /<HelpButton\b([\s\S]*?)\/>/g;
const TOPIC_LITERAL_RE = /\btopic\s*=\s*["']([^"']+)["']/;
const TOPIC_EXPR_RE = /\btopic\s*=\s*\{([^}]+)\}/;
const STRING_LITERAL_RE = /["']([^"']+)["']/g;
const RETURN_LITERAL_RE = /\breturn\s+["']([^"']+)["']/g;
const SHARED_HELP_IMPORT_RE = /\b(?:from\s+["'][^"']*|import\s*\([^)]*)features\/help/;

const EXPECTED_PLACEMENTS: Record<string, HelpTopicId[]> = {
  "app/w/[workspace]/p/[project]/alarms/page.tsx": ["alarm-rule", "alarm-triage"],
  "app/w/[workspace]/p/[project]/analyses/page.tsx": ["analyses"],
  "app/w/[workspace]/p/[project]/dashboard/page.tsx": ["dashboard"],
  "app/w/[workspace]/p/[project]/deployments/page.tsx": ["deployment-add", "deployment-add"],
  "app/w/[workspace]/p/[project]/logs/groups/[id]/page.tsx": ["group-triage"],
  "app/w/[workspace]/p/[project]/logs/groups/page.tsx": ["group-triage"],
  "app/w/[workspace]/p/[project]/logs/page.tsx": ["logs-search"],
  "app/w/[workspace]/p/[project]/sources/page.tsx": ["source-choose"],
  "features/alarms/components/CreateRuleModal.tsx": ["alarm-rule"],
  "features/apiKeys/components/ApiKeysView.tsx": ["api-key"],
  "features/apiKeys/components/CreateKeyDialog.tsx": ["api-key"],
  "features/logs/components/GroupMerge.tsx": ["group-merge"],
  "features/members/components/CreateStaffModal.tsx": ["staff-create"],
  "features/members/components/EditMemberModal.tsx": ["member-roles"],
  "features/members/components/InviteModal.tsx": ["member-invite"],
  "features/members/components/MembersPanel.tsx": ["member-invite"],
  "features/settings/components/NotificationSettings.tsx": [
    "notify-email",
    "notify-slack",
    "notify-webhook",
  ],
  "features/sources/components/AddSourceModal.tsx": [
    "source-choose",
    "source-host",
    "source-http",
    "source-ssh",
  ],
  "features/workspaces/components/CreateProjectModal.tsx": ["project-create"],
  "features/workspaces/components/ProjectsPanel.tsx": ["project-create"],
};

function walkSourceFiles(dir: string, skipDir?: string): string[] {
  const results: string[] = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const fullPath = join(dir, entry.name);
    if (skipDir && fullPath === skipDir) continue;
    if (entry.isDirectory()) {
      results.push(...walkSourceFiles(fullPath, skipDir));
    } else if (
      /\.(ts|tsx)$/.test(entry.name) &&
      !entry.name.endsWith(".d.ts") &&
      !/\.test\.(ts|tsx)$/.test(entry.name)
    ) {
      results.push(fullPath);
    }
  }
  return results;
}

function readSourceWizardTopics(knownIds: ReadonlySet<string>): string[] {
  const content = readFileSync(SOURCE_HELP_TOPIC_PATH, "utf8");
  const ids = new Set<string>();
  for (const ret of content.matchAll(RETURN_LITERAL_RE)) {
    if (knownIds.has(ret[1])) ids.add(ret[1]);
  }
  return [...ids].sort();
}

function usesSourceWizardTopic(exprText: string, content: string): boolean {
  if (/\bsourceWizardHelpTopic\s*\(/.test(exprText)) return true;
  if (!/^[A-Za-z_$][\w$]*$/.test(exprText)) return false;
  const bindingRe = new RegExp(
    `\\b(?:const|let|var)\\s+${exprText}\\s*=\\s*sourceWizardHelpTopic\\s*\\(`,
  );
  return bindingRe.test(content);
}

function collectPlacements(knownIds: ReadonlySet<string>): Record<string, string[]> {
  const sourceWizardTopics = readSourceWizardTopics(knownIds);
  const placements: Record<string, string[]> = {};

  const files = [
    ...walkSourceFiles(join(ROOT, "app")),
    ...walkSourceFiles(join(ROOT, "features"), HELP_DIR),
  ];

  for (const filePath of files) {
    const rel = relative(ROOT, filePath).replaceAll("\\", "/");
    const content = readFileSync(filePath, "utf8");
    const matches = [...content.matchAll(HELP_BUTTON_RE)];
    if (matches.length === 0) continue;

    const topics: string[] = [];
    for (const match of matches) {
      const attrs = match[1];
      const literal = TOPIC_LITERAL_RE.exec(attrs);
      if (literal) {
        topics.push(literal[1]);
        continue;
      }

      const expr = TOPIC_EXPR_RE.exec(attrs);
      if (!expr) continue;

      const exprText = expr[1].trim();
      const inlineIds = [...exprText.matchAll(STRING_LITERAL_RE)]
        .map((m) => m[1])
        .filter((id) => knownIds.has(id));
      if (inlineIds.length > 0) {
        topics.push(...inlineIds);
      } else if (usesSourceWizardTopic(exprText, content)) {
        topics.push(...sourceWizardTopics);
      }
    }

    placements[rel] = topics.sort();
  }

  return placements;
}

describe("help button placement", () => {
  it("places every HelpButton on its expected screen with the expected topic ids", () => {
    const topicIds = Object.keys(HELP_TOPICS) as HelpTopicId[];
    const knownIds = new Set<string>(topicIds);
    const placements = collectPlacements(knownIds);

    expect(placements).toEqual(EXPECTED_PLACEMENTS);

    const used = new Set(Object.values(placements).flat());
    const unused = topicIds.filter((id) => !used.has(id));
    expect(unused).toEqual([]);
  });

  it("never imports features/help from shared/", () => {
    const sharedFiles = walkSourceFiles(join(ROOT, "shared"));
    const offenders = sharedFiles
      .filter((filePath) => SHARED_HELP_IMPORT_RE.test(readFileSync(filePath, "utf8")))
      .map((filePath) => relative(ROOT, filePath).replaceAll("\\", "/"));

    expect(offenders).toEqual([]);
  });
});
