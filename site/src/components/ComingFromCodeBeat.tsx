import { useId, useState, type KeyboardEvent } from "react";
import { COMING_FROM_COUNT as MIGRATION_GUIDE_COUNT } from "../generated/docsMeta";
import { COMING_FROM_DIFFS } from "../data/siteData";
import type { CodeLang } from "../lib/highlight";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";
import { CodeCompareBlock } from "./Primitives";
import { StatusTag } from "./StatusTag";

function resolveLegacyLang(lang: CodeLang): CodeLang {
  return lang === "c" ? "java" : lang;
}

function countLines(code: string): number {
  return code.trim().split("\n").length;
}

export function ComingFromCodeBeat() {
  const baseId = useId();
  const [activeId, setActiveId] = useState<string>(() => COMING_FROM_DIFFS[0]?.id ?? "neoforge");

  const activeIdx = Math.max(
    0,
    COMING_FROM_DIFFS.findIndex((item) => item.id === activeId)
  );
  const active = COMING_FROM_DIFFS[activeIdx] ?? COMING_FROM_DIFFS[0];

  if (!active) return null;

  const legacyLines = countLines(active.legacyCode);
  const bloodLines = countLines(active.bloodCode);

  const onTabKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const total = COMING_FROM_DIFFS.length;
    if (total === 0) return;
    let nextIdx = -1;
    if (e.key === "ArrowRight") nextIdx = (idx + 1) % total;
    else if (e.key === "ArrowLeft") nextIdx = (idx - 1 + total) % total;
    else if (e.key === "Home") nextIdx = 0;
    else if (e.key === "End") nextIdx = total - 1;
    if (nextIdx >= 0) {
      e.preventDefault();
      const target = COMING_FROM_DIFFS[nextIdx];
      if (target) {
        setActiveId(target.id);
        document.getElementById(`${baseId}-tab-${target.id}`)?.focus();
      }
    }
  };

  return (
    <div className="stage-shell cf-diff">
      <div className="stage-bar cf-diff-bar">
        <div className="tabs cf-diff-tabs" role="tablist" aria-label="Compare legacy Java modding stack with Marrow">
          {COMING_FROM_DIFFS.map((item, idx) => {
            const selected = item.id === active.id;
            return (
              <button
                key={item.id}
                id={`${baseId}-tab-${item.id}`}
                type="button"
                role="tab"
                className="tab cf-diff-tab"
                aria-selected={selected}
                aria-controls={`${baseId}-panel`}
                data-active={selected}
                tabIndex={selected ? 0 : -1}
                onClick={() => setActiveId(item.id)}
                onKeyDown={(e) => onTabKeyDown(e, idx)}
              >
                {item.label}
              </button>
            );
          })}
        </div>

        <div className="cf-diff-meta" style={{ display: "inline-flex", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
          <span className="cf-diff-lines mono tnum bench-parity-meta">
            {legacyLines} lines -&gt; {bloodLines} lines
          </span>
          <StatusTag tone="neutral" className="cf-diff-delta">
            {active.delta}
          </StatusTag>
        </div>
      </div>

      <div
        id={`${baseId}-panel`}
        className="cf-diff-stage"
        role="tabpanel"
        aria-labelledby={`${baseId}-tab-${active.id}`}
      >
        <CodeCompareBlock
          defaultMode="split"
          left={{
            badge: "Legacy",
            label: active.legacyTitle,
            filename: active.legacyTitle,
            lang: resolveLegacyLang(active.legacyLang),
            code: active.legacyCode,
          }}
          right={{
            badge: "Marrow",
            label: active.bloodTitle,
            filename: active.bloodTitle,
            lang: "blood",
            code: active.bloodCode,
          }}
        />
      </div>

      <div className="cf-diff-foot stack-foot">
        <p className="cf-diff-summary hero-caption" style={{ margin: 0, maxWidth: "62ch" }}>
          {active.summary}
        </p>
        <nav className="cf-diff-links" aria-label="Migration guides" style={{ display: "inline-flex", alignItems: "center", gap: 18, flexWrap: "wrap" }}>
          <Link href={`/docs/${active.guideSlug}/`} className="text-link">
            <span>{active.label} migration guide</span>
            <IconArrowRight size={13} />
          </Link>
          <Link href="/docs/coming-from/" className="text-link cf-diff-all">
            <span className="tnum">All {MIGRATION_GUIDE_COUNT} migration guides</span>
            <IconArrowRight size={13} />
          </Link>
        </nav>
      </div>
    </div>
  );
}