import { createContext } from "react";

export const TutorialContext = createContext<{
  openLibrary: (trigger: HTMLButtonElement | null) => void;
  startCurrent?: (trigger: HTMLButtonElement) => void;
  active: boolean;
} | null>(null);
