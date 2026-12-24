import { AnalysisType } from "@/shared/types/common.types";

export interface AnalysisResultDto {
  id: number;
  logGroupId?: number;
  logEntryId?: number;
  sourceId?: number;
  rootCause: string;
  suggestion: string;
  /** English of the two texts above; missing for AI answers and analyses of earlier versions. */
  rootCauseEn?: string | null;
  suggestionEn?: string | null;
  affectedDeployment?: string;
  confidenceScore: number;
  engineType: AnalysisType;
  analyzedAt: string;
}
