import { redirect } from "next/navigation";
import { buildProjectPath } from "@/features/workspaces/hooks/projectPath";

export default async function ProjectIndexPage({
  params,
}: {
  params: Promise<{ workspace: string; project: string }>;
}) {
  const { workspace, project } = await params;
  redirect(
    buildProjectPath(decodeURIComponent(workspace), decodeURIComponent(project), "/dashboard"),
  );
}
