import { expect, test, vi } from "vitest";
import { replaceBrowserLocation } from "./browserLocation";

test("replaceBrowserLocation delegates the validated target to the browser", () => {
  const replace = vi.fn();
  replaceBrowserLocation("/contracts?page=2", replace);
  expect(replace).toHaveBeenCalledWith("/contracts?page=2");
});
