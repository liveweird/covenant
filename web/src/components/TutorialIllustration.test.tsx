import { expect, test } from "vitest";
import { renderWithProviders, screen } from "../test/render";
import TutorialIllustration, { type TutorialIllustrationKind } from "./TutorialIllustration";

const kinds: readonly TutorialIllustrationKind[] = [
  "hierarchy",
  "contractFormats",
  "releaseLines",
  "reviewFlow",
  "inference",
  "findings",
  "environments",
  "toadieUsage",
];

test.each(kinds)("%s tutorial illustration has an accessible description", (kind) => {
  renderWithProviders(<TutorialIllustration kind={kind} />);

  expect(screen.getByRole("figure", { name: /\S/ })).toBeVisible();
});
