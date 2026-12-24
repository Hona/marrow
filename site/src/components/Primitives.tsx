import { useEffect, useId, useMemo, useRef, useState, type CSSProperties, type ReactNode } from "react";
import { highlightCode, splitHighlightedLines, type CodeLang } from "../lib/highlight";
import { IconChevron } from "./Icons";
import { PxCheck, PxCopy } from "./PixelIcons";
import "../styles/code.css";

interface CodePane {
  badge?: string;
  label: string;
  lang: CodeLang;
  code: string;
  filename?: string;
  highlightLines?: number[];
}

const COMPARE_MODE_KEY = "marrow:code-compare-mode";
const COMPARE_MODE_EVENT = "marrow:code-compare-mode";

const SR_ONLY_STYLE: CSSProperties = {
  position: "absolute",
  width: 1,
  height: 1,
  padding: 0,
  margin: -1,
  overflow: "hidden",
  clip: "rect(0, 0, 0, 0)",
  whiteSpace: "nowrap",
  border: 0,
};

export function Keycap({ children }: { children: ReactNode }) {
  return <kbd className="kbd">{children}</kbd>;
}

export { StatusTag } from "./StatusTag";
export type TagTone = "neutral" | "ink" | "ok" | "warn" | "danger" | "info" | "modeled";

export function CopyButton({
  text,
  label = "Copy",
  ariaLabel,
  iconOnly = false,
}: {
  text: string;
  label?: string;
  ariaLabel?: string;
  iconOnly?: boolean;
}) {
  const [copied, setCopied] = useState(false);
  const timerRef = useRef<number | null>(null);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      if (timerRef.current !== null) {
        window.clearTimeout(timerRef.current);
        timerRef.current = null;
      }
    };
  }, []);

  const onCopy = async () => {
    let ok = false;
    try {
      if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
        await navigator.clipboard.writeText(text);
        ok = true;
      }
    } catch {
      ok = false;
    }
    if (!ok) {
      try {
        const ta = document.createElement("textarea");
        ta.value = text;
        ta.setAttribute("readonly", "");
        ta.style.position = "fixed";
        ta.style.opacity = "0";
        document.body.appendChild(ta);
        ta.select();
        ok = document.execCommand("copy");
        document.body.removeChild(ta);
      } catch {
        ok = false;
      }
    }
    if (ok && mountedRef.current) {
      if (timerRef.current !== null) {
        window.clearTimeout(timerRef.current);
      }
      setCopied(true);
      timerRef.current = window.setTimeout(() => {
        timerRef.current = null;
        if (mountedRef.current) setCopied(false);
      }, 1500);
    }
  };

  const buttonLabel = ariaLabel ?? label;

  return (
    <button
      type="button"
      className={iconOnly ? "copy-btn is-icon" : "copy-btn"}
      data-copied={copied}
      onClick={onCopy}
      aria-label={copied ? "Copied" : buttonLabel}
      title={copied ? "Copied" : buttonLabel}
    >
      {copied ? <PxCheck size={10} /> : <PxCopy size={11} />}
      {!iconOnly && (
        <span className="copy-btn-lbl">
          <span className={copied ? "is-hidden" : undefined}>{label}</span>
          <span className={copied ? undefined : "is-hidden"} aria-hidden={!copied}>
            Copied
          </span>
        </span>
      )}
      <span role="status" aria-live="polite" style={SR_ONLY_STYLE}>
        {copied ? "Copied to clipboard" : ""}
      </span>
    </button>
  );
}

function HighlightedPre({
  code,
  lang,
  highlightLines,
  className,
  ariaHidden,
  tabIndex,
}: {
  code: string;
  lang: CodeLang;
  highlightLines?: number[];
  className?: string;
  ariaHidden?: boolean;
  tabIndex?: number;
}) {
  const html = useMemo(() => highlightCode(code, lang), [code, lang]);
  const lineSet = useMemo(
    () => (highlightLines && highlightLines.length > 0 ? new Set(highlightLines) : null),
    [highlightLines]
  );
  const lines = useMemo(() => (lineSet ? splitHighlightedLines(html) : null), [html, lineSet]);

  return (
    <pre
      className={className ? `code-pre ${className}` : "code-pre"}
      aria-hidden={ariaHidden || undefined}
      tabIndex={tabIndex}
    >
      {lines && lineSet ? (
        <code>
          {lines.map((line, i) => (
            <span
              key={i}
              className={lineSet.has(i + 1) ? "code-line is-diff" : "code-line"}
              dangerouslySetInnerHTML={{ __html: line.length > 0 ? line : " " }}
            />
          ))}
        </code>
      ) : (
        <code dangerouslySetInnerHTML={{ __html: html }} />
      )}
    </pre>
  );
}

function CodeDisclosure({
  disclosureLabel,
  disclosureCode,
}: {
  disclosureLabel?: string;
  disclosureCode?: { lang: CodeLang; code: string; label?: string };
}) {
  const [open, setOpen] = useState(false);
  if (!disclosureLabel || !disclosureCode) return null;
  return (
    <div>
      <button type="button" className="disclose-btn" aria-expanded={open} onClick={() => setOpen((v) => !v)}>
        <IconChevron size={12} />
        <span>{disclosureLabel}</span>
      </button>
      {open && (
        <div className="disclose-body">
          <CodeBlock
            code={disclosureCode.code}
            lang={disclosureCode.lang}
            label={disclosureCode.label ?? disclosureCode.lang}
          />
        </div>
      )}
    </div>
  );
}

function resolvePaneMeta(pane: CodePane): { badge?: string; title: string; copyAria: string } {
  const badge = pane.badge ?? (pane.filename ? pane.label : undefined);
  const title = pane.filename ?? pane.label;
  const copyAria = badge ? `Copy ${badge} (${title})` : `Copy ${title}`;
  return { badge, title, copyAria };
}

export interface CodeCompareBlockProps {
  left: CodePane;
  right: CodePane;
  defaultMode?: "split" | "tabs";
  disclosureLabel?: string;
  disclosureCode?: { lang: CodeLang; code: string; label?: string };
}

export function CodeCompareBlock({
  left,
  right,
  defaultMode = "split",
  disclosureLabel,
  disclosureCode,
}: CodeCompareBlockProps) {
  const baseId = useId();
  const [mode, setMode] = useState<"split" | "tabs">(defaultMode);
  const [tabIdx, setTabIdx] = useState<0 | 1>(0);
  const [isNarrow, setIsNarrow] = useState(false);
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);

  useEffect(() => {
    try {
      const saved = window.localStorage.getItem(COMPARE_MODE_KEY);
      if (saved === "split" || saved === "tabs") setMode(saved);
    } catch {
      // Ignore storage access restrictions.
    }
    const onSync = (e: Event) => {
      const detail = (e as CustomEvent<string>).detail;
      if (detail === "split" || detail === "tabs") setMode(detail);
    };
    window.addEventListener(COMPARE_MODE_EVENT, onSync);
    return () => window.removeEventListener(COMPARE_MODE_EVENT, onSync);
  }, []);

  useEffect(() => {
    if (typeof window === "undefined" || typeof window.matchMedia !== "function") return;
    const mq = window.matchMedia("(max-width: 899px)");
    const update = () => setIsNarrow(mq.matches);
    update();
    mq.addEventListener("change", update);
    return () => mq.removeEventListener("change", update);
  }, []);

  const updateMode = (next: "split" | "tabs") => {
    setMode(next);
    try {
      window.localStorage.setItem(COMPARE_MODE_KEY, next);
      window.dispatchEvent(new CustomEvent(COMPARE_MODE_EVENT, { detail: next }));
    } catch {
      // Ignore storage access restrictions.
    }
  };

  const panes = [
    { pane: left, meta: resolvePaneMeta(left), idx: 0 as const },
    { pane: right, meta: resolvePaneMeta(right), idx: 1 as const },
  ];
  const activeEntry = panes[tabIdx];
  const singlePaneActive = isNarrow || mode === "tabs";
  const summaryLeft = panes[0].meta.badge ?? panes[0].meta.title;
  const summaryRight = panes[1].meta.badge ?? panes[1].meta.title;

  return (
    <div className="code-block-outer">
      <div className="code-wrap code-compare" data-mode={mode}>
        <div className="code-bar code-compare-bar">
          <div className="code-tabs code-compare-tabs" role="tablist" aria-label="Compare implementations">
            {panes.map(({ meta, idx }) => {
              const selected = idx === tabIdx;
              return (
                <button
                  key={idx}
                  ref={(el) => {
                    tabRefs.current[idx] = el;
                  }}
                  id={`${baseId}-tab-${idx}`}
                  type="button"
                  role="tab"
                  className="code-tab"
                  tabIndex={selected ? 0 : -1}
                  aria-selected={selected}
                  aria-controls={`${baseId}-panel-${idx}`}
                  data-active={selected}
                  title={meta.title}
                  onClick={() => setTabIdx(idx)}
                  onKeyDown={(e) => {
                    if (e.key === "ArrowRight" || e.key === "ArrowLeft" || e.key === "Home" || e.key === "End") {
                      e.preventDefault();
                      const nextIdx: 0 | 1 = e.key === "Home" ? 0 : e.key === "End" ? 1 : idx === 0 ? 1 : 0;
                      setTabIdx(nextIdx);
                      tabRefs.current[nextIdx]?.focus();
                    }
                  }}
                >
                  {meta.badge && meta.badge !== meta.title ? (
                    <>
                      <span className="code-tab-badge">{meta.badge}</span>
                      <span className="code-tab-file mono">{meta.title}</span>
                    </>
                  ) : (
                    <span className="mono">{meta.title}</span>
                  )}
                </button>
              );
            })}
          </div>

          <span className="code-compare-summary">
            <span>{summaryLeft}</span>
            <span className="code-compare-vs" aria-hidden="true">
              vs
            </span>
            <span>{summaryRight}</span>
          </span>

          <div className="code-compare-actions">
            <div className="whispers code-compare-mode" role="group" aria-label="Comparison layout">
              <button
                type="button"
                className="whisper"
                aria-pressed={mode === "split"}
                data-active={mode === "split"}
                onClick={() => updateMode("split")}
              >
                Split
              </button>
              <button
                type="button"
                className="whisper"
                aria-pressed={mode === "tabs"}
                data-active={mode === "tabs"}
                onClick={() => updateMode("tabs")}
              >
                Tabs
              </button>
            </div>
            <div className="code-compare-single-copy">
              <CopyButton text={activeEntry.pane.code} ariaLabel={activeEntry.meta.copyAria} />
            </div>
          </div>
        </div>

        <div className="code-compare-body">
          {panes.map(({ pane, meta, idx }) => {
            const isActive = idx === tabIdx;
            const hiddenInTabs = singlePaneActive && !isActive;
            return (
              <div
                key={idx}
                id={`${baseId}-panel-${idx}`}
                className={`code-compare-pane ${isActive ? "is-active" : "is-inactive"}`}
                role={singlePaneActive ? "tabpanel" : undefined}
                aria-labelledby={singlePaneActive ? `${baseId}-tab-${idx}` : undefined}
                aria-hidden={hiddenInTabs || undefined}
              >
                <div className="code-compare-pane-head">
                  <div className="code-compare-pane-meta" title={meta.title}>
                    {meta.badge && meta.badge !== meta.title && <span className="code-compare-badge">{meta.badge}</span>}
                    <span className="code-compare-file mono">{meta.title}</span>
                  </div>
                  <CopyButton text={pane.code} ariaLabel={meta.copyAria} />
                </div>
                <HighlightedPre
                  code={pane.code}
                  lang={pane.lang}
                  highlightLines={pane.highlightLines}
                  tabIndex={hiddenInTabs ? -1 : undefined}
                />
              </div>
            );
          })}
        </div>
      </div>

      <CodeDisclosure disclosureLabel={disclosureLabel} disclosureCode={disclosureCode} />
    </div>
  );
}

export function CodeBlock({
  code,
  lang = "blood",
  label,
  tabs,
  highlightLines,
  disclosureLabel,
  disclosureCode,
  compact,
}: {
  code?: string;
  lang?: CodeLang;
  label?: string;
  tabs?: { label: string; lang: CodeLang; code: string; highlightLines?: number[] }[];
  highlightLines?: number[];
  disclosureLabel?: string;
  disclosureCode?: { lang: CodeLang; code: string; label?: string };
  compact?: boolean;
}) {
  const [tabIdx, setTabIdx] = useState(0);

  const hasTabs = Boolean(tabs && tabs.length > 1);
  const active =
    tabs && tabs.length > 0
      ? tabs[tabIdx] ?? tabs[0]!
      : { label: label ?? lang, lang, code: code ?? "", highlightLines };

  return (
    <div className="code-block-outer">
      <div className="code-wrap">
        {!compact && (
          <div className={hasTabs ? "code-bar is-tabbed" : "code-bar"}>
            {hasTabs && tabs ? (
              <div className="code-tabs" role="tablist">
                {tabs.map((t, i) => (
                  <button
                    key={t.label}
                    type="button"
                    role="tab"
                    className="code-tab"
                    aria-selected={i === tabIdx}
                    data-active={i === tabIdx}
                    onClick={() => setTabIdx(i)}
                  >
                    <span className="mono">{t.label}</span>
                  </button>
                ))}
              </div>
            ) : (
              <span className="code-lang">{active.label}</span>
            )}
            <CopyButton text={active.code} />
          </div>
        )}
        {hasTabs && tabs ? (
          <div className="code-stack">
            {tabs.map((t, i) => (
              <HighlightedPre
                key={t.label}
                code={t.code}
                lang={t.lang}
                highlightLines={t.highlightLines}
                className={i === tabIdx ? undefined : "is-hidden"}
                ariaHidden={i !== tabIdx}
                tabIndex={i === tabIdx ? undefined : -1}
              />
            ))}
          </div>
        ) : (
          <HighlightedPre code={active.code} lang={active.lang} highlightLines={active.highlightLines} />
        )}
      </div>
      <CodeDisclosure disclosureLabel={disclosureLabel} disclosureCode={disclosureCode} />
    </div>
  );
}

export function ShareBar({ pct, muted }: { pct: number; muted?: boolean }) {
  const clamped = Math.max(0, Math.min(100, pct));
  return (
    <div className="sharebar">
      <div
        className="sharebar-fill"
        style={{
          width: clamped > 0 ? `max(2px, ${clamped.toFixed(2)}%)` : "0%",
          background: muted ? "var(--surface-4)" : "var(--ink)",
        }}
      />
    </div>
  );
}
