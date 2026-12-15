import { z } from "zod";
import { slugProblem } from "./slug";

export const NAME_MAX_LENGTH = 100;

/** Name and slug of a workspace or project. Messages are keys of the "validation" namespace. */
export const namedSlugSchema = z.object({
  name: z.string().trim().min(1, "required").max(NAME_MAX_LENGTH, "max100"),
  slug: z
    .string()
    .trim()
    .superRefine((slug, ctx) => {
      const problem = slugProblem(slug);
      if (problem) {
        ctx.addIssue({
          code: "custom",
          message: problem === "reserved" ? "slugReserved" : "slugInvalid",
        });
      }
    }),
});

export type NamedSlugValues = z.infer<typeof namedSlugSchema>;
