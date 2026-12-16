import type { ParseKeys } from "i18next";
import type { TutorialIllustrationKind } from "../components/TutorialIllustration";
import {
  contractsPath,
  errorsPath,
  hierarchyPath,
  inferContractPath,
  lifecycleOverviewPath,
  reviewInboxPath,
} from "../utils/contractLinks";
import { environmentsPath } from "../utils/environmentLinks";
import { teamsPath } from "../utils/teamLinks";
import { toadieConnectionsPath } from "../utils/toadieLinks";

export type TutorialStep = {
  title: ParseKeys;
  body: ParseKeys;
  /** A stable `data-tour` token. Omitted steps are presented in the centre of the page. */
  target?: string;
  illustration?: TutorialIllustrationKind;
};

export const appTour: readonly TutorialStep[] = [
  { title: "tutorials.app.welcome.title", body: "tutorials.app.welcome.body" },
  {
    title: "tutorials.app.navigation.title",
    body: "tutorials.app.navigation.body",
    target: "navigation",
  },
  { title: "tutorials.app.search.title", body: "tutorials.app.search.body", target: "search" },
  {
    title: "tutorials.app.account.title",
    body: "tutorials.app.account.body",
    target: "user-menu",
  },
];

/** Read-only introductions for every leaf in the shared sidebar navigation model. */
export const featureTutorials: Readonly<Record<string, readonly TutorialStep[]>> = {
  [hierarchyPath]: [
    {
      title: "tutorials.features.hierarchy.overview.title",
      body: "tutorials.features.hierarchy.overview.body",
      target: "page-heading",
      illustration: "hierarchy",
    },
    {
      title: "tutorials.features.hierarchy.browse.title",
      body: "tutorials.features.hierarchy.browse.body",
    },
  ],
  [contractsPath]: [
    {
      title: "tutorials.features.contracts.overview.title",
      body: "tutorials.features.contracts.overview.body",
      target: "page-heading",
      illustration: "contractFormats",
    },
    {
      title: "tutorials.features.contracts.workflow.title",
      body: "tutorials.features.contracts.workflow.body",
    },
    {
      title: "tutorials.features.contracts.ownership.title",
      body: "tutorials.features.contracts.ownership.body",
    },
  ],
  [lifecycleOverviewPath]: [
    {
      title: "tutorials.features.lifecycle.overview.title",
      body: "tutorials.features.lifecycle.overview.body",
      target: "page-heading",
      illustration: "releaseLines",
    },
    {
      title: "tutorials.features.lifecycle.readiness.title",
      body: "tutorials.features.lifecycle.readiness.body",
    },
  ],
  [reviewInboxPath]: [
    {
      title: "tutorials.features.reviews.overview.title",
      body: "tutorials.features.reviews.overview.body",
      target: "page-heading",
      illustration: "reviewFlow",
    },
    {
      title: "tutorials.features.reviews.decisions.title",
      body: "tutorials.features.reviews.decisions.body",
    },
  ],
  [inferContractPath]: [
    {
      title: "tutorials.features.infer.overview.title",
      body: "tutorials.features.infer.overview.body",
      target: "page-heading",
      illustration: "inference",
    },
    {
      title: "tutorials.features.infer.sources.title",
      body: "tutorials.features.infer.sources.body",
    },
    {
      title: "tutorials.features.infer.safety.title",
      body: "tutorials.features.infer.safety.body",
    },
  ],
  [errorsPath]: [
    {
      title: "tutorials.features.errors.overview.title",
      body: "tutorials.features.errors.overview.body",
      target: "page-heading",
      illustration: "findings",
    },
    {
      title: "tutorials.features.errors.triage.title",
      body: "tutorials.features.errors.triage.body",
    },
  ],
  "/domains": [
    {
      title: "tutorials.features.domains.overview.title",
      body: "tutorials.features.domains.overview.body",
      target: "page-heading",
    },
    {
      title: "tutorials.features.domains.management.title",
      body: "tutorials.features.domains.management.body",
    },
  ],
  "/systems": [
    {
      title: "tutorials.features.systems.overview.title",
      body: "tutorials.features.systems.overview.body",
      target: "page-heading",
    },
    {
      title: "tutorials.features.systems.management.title",
      body: "tutorials.features.systems.management.body",
    },
  ],
  [environmentsPath]: [
    {
      title: "tutorials.features.environments.overview.title",
      body: "tutorials.features.environments.overview.body",
      target: "page-heading",
      illustration: "environments",
    },
    {
      title: "tutorials.features.environments.targets.title",
      body: "tutorials.features.environments.targets.body",
    },
    {
      title: "tutorials.features.environments.security.title",
      body: "tutorials.features.environments.security.body",
    },
  ],
  [teamsPath]: [
    {
      title: "tutorials.features.teams.overview.title",
      body: "tutorials.features.teams.overview.body",
      target: "page-heading",
    },
    {
      title: "tutorials.features.teams.ownership.title",
      body: "tutorials.features.teams.ownership.body",
    },
  ],
  "/users": [
    {
      title: "tutorials.features.users.overview.title",
      body: "tutorials.features.users.overview.body",
      target: "page-heading",
    },
    {
      title: "tutorials.features.users.credentials.title",
      body: "tutorials.features.users.credentials.body",
    },
  ],
  "/feature-flags": [
    {
      title: "tutorials.features.featureFlags.overview.title",
      body: "tutorials.features.featureFlags.overview.body",
      target: "page-heading",
    },
    {
      title: "tutorials.features.featureFlags.actions.title",
      body: "tutorials.features.featureFlags.actions.body",
    },
  ],
  [toadieConnectionsPath]: [
    {
      title: "tutorials.features.toadie.overview.title",
      body: "tutorials.features.toadie.overview.body",
      target: "page-heading",
      illustration: "toadieUsage",
    },
    {
      title: "tutorials.features.toadie.mapping.title",
      body: "tutorials.features.toadie.mapping.body",
    },
    {
      title: "tutorials.features.toadie.freshness.title",
      body: "tutorials.features.toadie.freshness.body",
    },
  ],
};
