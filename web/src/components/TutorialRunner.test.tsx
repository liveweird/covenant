import userEvent from "@testing-library/user-event";
import { expect, test, vi } from "vitest";
import { renderWithProviders, screen, within } from "../test/render";
import { appTour, featureTutorials } from "../tutorials/definitions";
import TutorialRunner from "./TutorialRunner";

test("the app tour displays named steps, supports Back, and reports completion", async () => {
  const onClose = vi.fn();
  renderWithProviders(<TutorialRunner definitions={appTour} feature={false} pathname="/" onClose={onClose} />);
  const user = userEvent.setup();
  const step = within(await screen.findByRole("dialog"));
  expect(step.getByText("Step 1 of 4")).toBeVisible();
  expect(step.queryByRole("button", { name: "Back" })).not.toBeInTheDocument();
  await user.click(step.getByRole("button", { name: "Next" }));
  expect(await screen.findByText("Step 2 of 4")).toBeVisible();
  await user.click(screen.getByRole("button", { name: "Back" }));
  expect(await screen.findByText("Step 1 of 4")).toBeVisible();
  for (const current of [2, 3, 4]) {
    await user.click(screen.getByRole("button", { name: "Next" }));
    expect(await screen.findByText(`Step ${current} of 4`)).toBeVisible();
  }
  await user.click(screen.getByRole("button", { name: "Done" }));
  expect(onClose).toHaveBeenCalledOnce();
});

test("a feature tour waits for its route heading and can exit its illustrated step", async () => {
  const onClose = vi.fn();
  const tour = <TutorialRunner definitions={featureTutorials["/"]} feature pathname="/" onClose={onClose} />;
  const { rerender } = renderWithProviders(
    <><h2 data-tour="page-heading" data-tour-path="/contracts">Old heading</h2>{tour}</>,
  );
  expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  rerender(<><h2 data-tour="page-heading" data-tour-path="/">Hierarchy</h2>{tour}</>);

  const step = within(await screen.findByRole("dialog"));
  expect(step.getByRole("figure")).toBeVisible();
  const user = userEvent.setup();
  await user.click(step.getByRole("button", { name: "Exit tutorial" }));
  expect(onClose).toHaveBeenCalledOnce();
});
