import type { ParseKeys } from "i18next";
import type { ComponentType, ReactNode } from "react";
import { useTranslation } from "react-i18next";
import classes from "./TutorialIllustration.module.css";

export type TutorialIllustrationKind =
  | "hierarchy"
  | "contractFormats"
  | "releaseLines"
  | "reviewFlow"
  | "inference"
  | "findings"
  | "environments"
  | "toadieUsage";

function Arrow({ children = "↓" }: { children?: ReactNode }) {
  return <span className={classes.arrow} aria-hidden="true">{children}</span>;
}

function HierarchyIllustration() {
  const { t } = useTranslation();
  return (
    <div className={classes.nested} aria-hidden="true">
      <strong>{t("tutorials.illustrations.hierarchy.domain")}</strong>
      <div className={classes.nestedLevel}>
        <strong>{t("tutorials.illustrations.hierarchy.system")}</strong>
        <div className={classes.nestedLevel}>
          <strong>{t("tutorials.illustrations.hierarchy.contract")}</strong>
          <div className={classes.versionRow}>
            <span>{t("tutorials.illustrations.hierarchy.versionOne")}</span>
            <span>{t("tutorials.illustrations.hierarchy.versionTwo")}</span>
          </div>
        </div>
      </div>
    </div>
  );
}

function ContractFormatsIllustration() {
  const { t } = useTranslation();
  const formats = [
    ["OpenAPI", "HTTP"],
    ["AsyncAPI", "Kafka"],
    ["ODCS", "PostgreSQL"],
  ] as const;
  return (
    <div className={classes.flow} aria-hidden="true">
      <div className={classes.threeColumns}>
        {formats.map(([name, protocol]) => (
          <div className={classes.card} key={name}>
            <strong>{name}</strong>
            <span>{protocol}</span>
          </div>
        ))}
      </div>
      <Arrow>↘ ↓ ↙</Arrow>
      <div className={classes.accentCard}>{t("tutorials.illustrations.contractFormats.catalog")}</div>
    </div>
  );
}

function ReleaseLinesIllustration() {
  const { t } = useTranslation();
  return (
    <div className={classes.twoColumns} aria-hidden="true">
      <div className={classes.lineCard}>
        <strong>{t("tutorials.illustrations.releaseLines.lineOne")}</strong>
        <span className={classes.version}>{t("tutorials.illustrations.releaseLines.versionOne")}</span>
        <span className={classes.recommended}>{t("tutorials.illustrations.releaseLines.recommended")}</span>
        <small>{t("tutorials.illustrations.releaseLines.supported")}</small>
      </div>
      <div className={classes.lineCard}>
        <strong>{t("tutorials.illustrations.releaseLines.lineTwo")}</strong>
        <span className={classes.version}>{t("tutorials.illustrations.releaseLines.versionTwo")}</span>
        <span className={classes.version}>{t("tutorials.illustrations.releaseLines.versionThree")}</span>
        <small>{t("tutorials.illustrations.releaseLines.independent")}</small>
      </div>
    </div>
  );
}

function ReviewFlowIllustration() {
  const { t } = useTranslation();
  return (
    <div className={classes.flow} aria-hidden="true">
      <div className={classes.accentCard}>{t("tutorials.illustrations.reviewFlow.proposed")}</div>
      <Arrow />
      <div className={classes.optionalCard}>
        <strong>{t("tutorials.illustrations.reviewFlow.optional")}</strong>
        <span>{t("tutorials.illustrations.reviewFlow.discussion")}</span>
      </div>
      <Arrow>↙ ↘</Arrow>
      <div className={classes.twoColumns}>
        <div className={classes.card}>{t("tutorials.illustrations.reviewFlow.approve")}</div>
        <div className={classes.card}>{t("tutorials.illustrations.reviewFlow.changes")}</div>
      </div>
    </div>
  );
}

function InferenceIllustration() {
  const { t } = useTranslation();
  const sources = [
    t("tutorials.illustrations.inference.http"),
    t("tutorials.illustrations.inference.messages"),
    t("tutorials.illustrations.inference.database"),
  ];
  return (
    <div className={classes.flow} aria-hidden="true">
      <div className={classes.threeColumns}>
        {sources.map((source) => <div className={classes.card} key={source}>{source}</div>)}
      </div>
      <Arrow>↘ ↓ ↙</Arrow>
      <div className={classes.accentCard}>
        <strong>{t("tutorials.illustrations.inference.draft")}</strong>
        <span>{t("tutorials.illustrations.inference.unsaved")}</span>
      </div>
    </div>
  );
}

function FindingsIllustration() {
  const { t } = useTranslation();
  return (
    <div className={classes.flow} aria-hidden="true">
      <div className={classes.checks}>
        <span>{t("findings.source.SCHEMA")}</span>
        <span>{t("findings.source.SEMANTIC")}</span>
        <span>{t("findings.source.LINT")}</span>
        <span>{t("findings.source.BREAKING")}</span>
        <span>{t("findings.source.SYSTEM")}</span>
      </div>
      <Arrow />
      <div className={classes.severityRow}>
        <span className={classes.error}>{t("tutorials.illustrations.findings.error")}</span>
        <span className={classes.warning}>{t("tutorials.illustrations.findings.warning")}</span>
        <span className={classes.info}>{t("tutorials.illustrations.findings.info")}</span>
      </div>
    </div>
  );
}

function EnvironmentsIllustration() {
  const { t } = useTranslation();
  return (
    <div className={classes.flow} aria-hidden="true">
      <div className={classes.accentCard}>{t("tutorials.illustrations.environments.environment")}</div>
      <Arrow>↙ ↓ ↘</Arrow>
      <div className={classes.threeColumns}>
        <div className={classes.card}><strong>HTTP</strong><span>OpenAPI</span></div>
        <div className={classes.card}><strong>Kafka</strong><span>AsyncAPI</span></div>
        <div className={classes.card}><strong>PostgreSQL</strong><span>ODCS</span></div>
      </div>
      <div className={classes.captionRow}>
        <span>{t("tutorials.illustrations.environments.tryIt")}</span>
        <span>{t("tutorials.illustrations.environments.observe")}</span>
      </div>
    </div>
  );
}

function ToadieUsageIllustration() {
  const { t } = useTranslation();
  return (
    <div className={classes.flow} aria-hidden="true">
      <div className={classes.card}>
        <strong>{t("tutorials.illustrations.toadieUsage.toadie")}</strong>
        <span>{t("tutorials.illustrations.toadieUsage.declarations")}</span>
      </div>
      <Arrow />
      <div className={classes.accentCard}>{t("tutorials.illustrations.toadieUsage.mapping")}</div>
      <Arrow>↙ ↘</Arrow>
      <div className={classes.twoColumns}>
        <div className={classes.card}>{t("tutorials.illustrations.toadieUsage.providers")}</div>
        <div className={classes.card}>{t("tutorials.illustrations.toadieUsage.consumers")}</div>
      </div>
      <small className={classes.note}>{t("tutorials.illustrations.toadieUsage.unknown")}</small>
    </div>
  );
}

const ILLUSTRATIONS: Record<TutorialIllustrationKind, ComponentType> = {
  hierarchy: HierarchyIllustration,
  contractFormats: ContractFormatsIllustration,
  releaseLines: ReleaseLinesIllustration,
  reviewFlow: ReviewFlowIllustration,
  inference: InferenceIllustration,
  findings: FindingsIllustration,
  environments: EnvironmentsIllustration,
  toadieUsage: ToadieUsageIllustration,
};

const DESCRIPTIONS: Record<TutorialIllustrationKind, ParseKeys> = {
  hierarchy: "tutorials.illustrations.hierarchy.description",
  contractFormats: "tutorials.illustrations.contractFormats.description",
  releaseLines: "tutorials.illustrations.releaseLines.description",
  reviewFlow: "tutorials.illustrations.reviewFlow.description",
  inference: "tutorials.illustrations.inference.description",
  findings: "tutorials.illustrations.findings.description",
  environments: "tutorials.illustrations.environments.description",
  toadieUsage: "tutorials.illustrations.toadieUsage.description",
};

export default function TutorialIllustration({ kind }: { kind: TutorialIllustrationKind }) {
  const { t } = useTranslation();
  const Illustration = ILLUSTRATIONS[kind];
  return (
    <figure className={classes.figure} aria-label={t(DESCRIPTIONS[kind])}>
      <Illustration />
    </figure>
  );
}
