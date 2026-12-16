import { useContext } from "react";
import userEvent from "@testing-library/user-event";
import { useLocation, useNavigate } from "react-router-dom";
import { expect, test, vi } from "vitest";
import { renderWithProviders, screen, waitFor, within } from "../test/render";
import { TutorialContext } from "../tutorials/context";
import { visibleSections } from "../utils/navigation";
import PageHeader from "./PageHeader";
import TutorialButton from "./TutorialButton";
import TutorialProvider from "./TutorialProvider";

vi.mock("./TutorialRunner", () => ({
  default: ({ feature, onClose }: { feature: boolean; onClose: () => void }) => (
    <button type="button" onClick={onClose}>{feature ? "End feature guide" : "End app tour"}</button>
  ),
}));

function DemoShell() {
  const { pathname } = useLocation();
  const navigate = useNavigate();
  const tutorials = useContext(TutorialContext);
  return (
    <>
      <button type="button" onClick={(event) => tutorials?.openLibrary(event.currentTarget)}>Choose a guide</button>
      <button type="button" onClick={() => void navigate(-1)}>Go back</button>
      <header><TutorialButton /></header>
      <main><PageHeader title={pathname} /></main>
    </>
  );
}

function renderTutorials(admin: boolean, route: string) {
  renderWithProviders(
    <TutorialProvider sections={visibleSections(admin)}><DemoShell /></TutorialProvider>,
    { route },
  );
}

test.each([false, true])("library and contextual launch follow the sidebar (admin: %s)", async (admin) => {
  renderTutorials(admin, "/users");
  const user = userEvent.setup();
  expect(Boolean(screen.queryByRole("button", { name: "How this page works" }))).toBe(admin);
  expect(screen.queryByRole("button", { name: "End feature guide" })).not.toBeInTheDocument();

  const chooser = screen.getByRole("button", { name: "Choose a guide" });
  await user.click(chooser);
  const library = within(screen.getByRole("dialog", { name: "Tutorials" }));
  expect(library.getByRole("button", { name: "Hierarchy" })).toBeVisible();
  expect(library.getByRole("button", { name: "Environments" })).toBeVisible();
  expect(Boolean(library.queryByRole("heading", { name: "Administration" }))).toBe(admin);
  expect(Boolean(library.queryByRole("button", { name: "Users" }))).toBe(admin);
  await user.click(library.getByRole("button", { name: "Quick app tour" }));
  await user.click(await screen.findByRole("button", { name: "End app tour" }));
  expect(screen.queryByRole("button", { name: "End app tour" })).not.toBeInTheDocument();
  await waitFor(() => expect(chooser).toHaveFocus());
});

test("launching from the library navigates to the guide, and Back dismisses it", async () => {
  renderTutorials(false, "/changelog");
  const user = userEvent.setup();
  const help = screen.getByRole("button", { name: "Tutorials" });
  await user.click(help);
  await user.click(within(screen.getByRole("dialog", { name: "Tutorials" })).getByRole("button", { name: "Contracts" }));
  expect(await screen.findByRole("heading", { name: "/contracts" })).toHaveAttribute("data-tour-path", "/contracts");
  expect(await screen.findByRole("button", { name: "End feature guide" })).toBeVisible();
  await user.click(screen.getByRole("button", { name: "Go back" }));
  expect(screen.getByRole("heading", { name: "/changelog" })).toBeVisible();
  expect(screen.queryByRole("button", { name: "End feature guide" })).not.toBeInTheDocument();
  await waitFor(() => expect(help).toHaveFocus());
});

test("the header button launches a supported landing page in place and remains replayable", async () => {
  renderTutorials(false, "/reviews/");
  const user = userEvent.setup();
  const help = screen.getByRole("button", { name: "How this page works" });
  await user.click(help);
  await user.keyboard("{Escape}");
  expect(screen.queryByRole("button", { name: "End feature guide" })).not.toBeInTheDocument();
  await waitFor(() => expect(help).toHaveFocus());
  await user.click(help);
  await user.click(await screen.findByRole("button", { name: "End feature guide" }));
  await waitFor(() => expect(help).toHaveFocus());
  expect(screen.getByRole("heading", { name: "/reviews/" })).toBeVisible();
});
