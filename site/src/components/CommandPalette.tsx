import { useCallback, useEffect, useId, useMemo, useRef, useState, type KeyboardEvent as ReactKeyboardEvent } from "react";
import { DOC_PAGES } from "../generated/docs";
import { API_MANIFEST } from "../generated/apiManifest";
import { getCachedSearchIndex, loadSearchIndex, type ApiSearchEntry } from "../lib/apiLoader";
import { useRoute } from "../lib/router";
import { useStore } from "../lib/store";
import { PxSearch } from "./PixelIcons";
import { Keycap, StatusTag } from "./Primitives";

const DEFAULT_LIMIT = 10;
const MAX_RESULTS = 16;
const MIN_SYMBOL_QUERY = 2;
const LIST_HEIGHT = "min(392px, calc(68vh - 52px))";
const FOCUSABLE_SELECTOR =
  'button:not([disabled]):not([tabindex="-1"]), [href]:not([tabindex="-1"]), input:not([disabled]):not([tabindex="-1"]), select:not([disabled]):not([tabindex="-1"]), textarea:not([disabled]):not([tabindex="-1"]), [tabindex]:not([tabindex="-1"])';

type CmdAction =
  | { kind: "route"; to: string }
  | { kind: "external"; href: string }
  | { kind: "play-demo" }
  | { kind: "compare-shaders" };

interface IndexedItem {
  id: string;
  label: string;
  group: string;
  hint?: string;
  action: CmdAction;
  labelLow: string;
  nameLow: string;
  metaLow: string;
  search: string;
}

interface BaseSearchIndex {
  defaultItems: readonly IndexedItem[];
  baseItems: readonly IndexedItem[];
}

const EMPTY_RESULTS: readonly IndexedItem[] = [];
let cachedBaseIndex: BaseSearchIndex | null = null;

function makeItem(item: {
  id: string;
  label: string;
  group: string;
  hint?: string;
  altName?: string;
  keywords?: string;
  action: CmdAction;
}): IndexedItem {
  const labelLow = item.label.toLowerCase();
  const nameLow = item.altName && item.altName.toLowerCase() !== labelLow ? item.altName.toLowerCase() : "";
  const metaLow = `${labelLow} ${item.hint ? item.hint.toLowerCase() : ""} ${item.group.toLowerCase()}`;
  const search = item.keywords ? `${metaLow} ${item.keywords.toLowerCase()}` : metaLow;
  return {
    id: item.id,
    label: item.label,
    group: item.group,
    hint: item.hint,
    action: item.action,
    labelLow,
    nameLow,
    metaLow,
    search,
  };
}

function getBaseIndex(): BaseSearchIndex {
  if (cachedBaseIndex) return cachedBaseIndex;

  const quickstart = DOC_PAGES.find((d) => d.slug === "quickstart");
  const navItems: IndexedItem[] = [
    makeItem({ id: "go-home", label: "Home", group: "Pages", hint: "/", action: { kind: "route", to: "/" } }),
    makeItem({ id: "go-download", label: "Download", group: "Pages", hint: "/download/", keywords: "install launcher cli agent versions releases minecraft 26.4.1", action: { kind: "route", to: "/download/" } }),
    makeItem({ id: "go-changelog", label: "Changelog", group: "Pages", hint: "/changelog/", keywords: "release notes versions history what changed", action: { kind: "route", to: "/changelog/" } }),
    makeItem({ id: "go-mods", label: "Mods", group: "Pages", hint: "/mods/", keywords: "catalog install", action: { kind: "route", to: "/mods/" } }),
    makeItem({ id: "go-packs", label: "Packs", group: "Pages", hint: "/packs/", keywords: "modpacks play", action: { kind: "route", to: "/packs/" } }),
    makeItem({ id: "go-shaders", label: "Shaders", group: "Pages", hint: "/shaders/", keywords: "bloodstream signature shaders looks solstice", action: { kind: "route", to: "/shaders/" } }),
    makeItem({ id: "go-submit", label: "Submit", group: "Pages", hint: "/submit/", keywords: "publish upload new pack look", action: { kind: "route", to: "/submit/" } }),
    makeItem({
      id: "go-docs",
      label: "Quickstart",
      group: "Docs",
      hint: "/docs/quickstart/",
      keywords: quickstart ? `${quickstart.group} ${quickstart.slug} ${quickstart.short} ${quickstart.summary}` : "start docs",
      action: { kind: "route", to: "/docs/quickstart/" },
    }),
    makeItem({ id: "go-api", label: "API reference", group: "Pages", hint: "/api/", action: { kind: "route", to: "/api/" } }),
    makeItem({ id: "go-pg", label: "Playground", group: "Pages", hint: "/playground/", action: { kind: "route", to: "/playground/" } }),
    makeItem({ id: "go-bench", label: "Benchmarks", group: "Home", hint: "#benchmarks", action: { kind: "route", to: "/#benchmarks" } }),
    makeItem({ id: "act-video", label: "View showcase", group: "Actions", action: { kind: "play-demo" } }),
    makeItem({ id: "act-compare", label: "Compare Signature Shaders", group: "Actions", action: { kind: "compare-shaders" } }),
    makeItem({
      id: "go-discord",
      label: "Discord community",
      group: "External",
      action: { kind: "external", href: "https://discord.gg/Pjcg2AEC5M" },
    }),
    makeItem({
      id: "go-x",
      label: "X (@usemarrow)",
      group: "External",
      keywords: "twitter x social usemarrow",
      action: { kind: "external", href: "https://x.com/usemarrow" },
    }),
    makeItem({
      id: "go-gh",
      label: "GitHub repository",
      group: "External",
      action: { kind: "external", href: "https://github.com/MarrowMC/marrow" },
    }),
    ...DOC_PAGES.filter((d) => d.slug !== "quickstart" && d.slug !== "changelog").map((d) =>
      makeItem({
        id: `doc-${d.slug}`,
        label: d.title,
        group: "Docs",
        hint: d.group,
        altName: d.short,
        keywords: `${d.slug} ${d.short} ${d.summary}`,
        action: { kind: "route", to: `/docs/${d.slug}/` },
      })
    ),
  ];

  const pkgItems: IndexedItem[] = API_MANIFEST.map((p) =>
    makeItem({
      id: `pkg-${p.pkg}`,
      label: p.pkg,
      group: "Package",
      hint: `T${p.tier} · ${p.itemCount}`,
      altName: p.path,
      keywords: `${p.path} ${p.summary} tier ${p.tier} t${p.tier} package api`,
      action: { kind: "route", to: `/api/?pkg=${encodeURIComponent(p.pkg)}` },
    })
  );

  cachedBaseIndex = {
    defaultItems: navItems.slice(0, DEFAULT_LIMIT),
    baseItems: [...navItems, ...pkgItems],
  };
  return cachedBaseIndex;
}

function matchesAll(text: string, tokens: readonly string[]): boolean {
  for (let i = 0; i < tokens.length; i++) {
    if (!text.includes(tokens[i])) return false;
  }
  return true;
}

function symbolToItem(s: ApiSearchEntry): IndexedItem {
  const label = `${s.pkg}.${s.name}`;
  return {
    id: `api-${s.id}`,
    label,
    group: "API",
    hint: s.kind,
    action: { kind: "route", to: `/api/#${s.id}` },
    labelLow: s.labelLow,
    nameLow: s.nameLow,
    metaLow: "",
    search: "",
  };
}

function runSearch(
  base: BaseSearchIndex,
  symbols: readonly ApiSearchEntry[] | null,
  rawQuery: string
): readonly IndexedItem[] {
  const q = rawQuery.trim().toLowerCase();
  if (!q) return base.defaultItems;

  const tokens = /\s/.test(q) ? q.split(/\s+/) : null;
  const exact: IndexedItem[] = [];
  const navLabel: IndexedItem[] = [];
  const apiPrefix: IndexedItem[] = [];
  const navRest: IndexedItem[] = [];
  const apiRest: IndexedItem[] = [];

  for (let i = 0; i < base.baseItems.length; i++) {
    const it = base.baseItems[i];
    if (!tokens) {
      if (it.labelLow === q || it.nameLow === q) {
        exact.push(it);
      } else if (it.metaLow.includes(q)) {
        navLabel.push(it);
      } else if (it.search.includes(q)) {
        navRest.push(it);
      }
    } else if (it.labelLow === q || it.nameLow === q) {
      exact.push(it);
    } else if (matchesAll(it.metaLow, tokens)) {
      navLabel.push(it);
    } else if (matchesAll(it.search, tokens)) {
      navRest.push(it);
    }
  }

  if (symbols && q.length >= MIN_SYMBOL_QUERY && exact.length < MAX_RESULTS) {
    for (let i = 0; i < symbols.length; i++) {
      const s = symbols[i];
      if (!tokens) {
        if (s.nameLow === q || s.labelLow === q) {
          exact.push(symbolToItem(s));
          if (exact.length >= MAX_RESULTS) break;
        } else if (
          exact.length + navLabel.length + apiPrefix.length < MAX_RESULTS &&
          (s.nameLow.startsWith(q) || s.labelLow.startsWith(q))
        ) {
          apiPrefix.push(symbolToItem(s));
        } else if (
          exact.length + navLabel.length + apiPrefix.length + navRest.length + apiRest.length < MAX_RESULTS &&
          (s.nameLow.includes(q) || s.labelLow.includes(q) || s.sigLow.includes(q))
        ) {
          apiRest.push(symbolToItem(s));
        }
      } else {
        const combined = `${s.labelLow} ${s.kind} ${s.sigLow}`;
        if (s.labelLow === q) {
          exact.push(symbolToItem(s));
          if (exact.length >= MAX_RESULTS) break;
        } else if (
          exact.length + navLabel.length + apiPrefix.length < MAX_RESULTS &&
          matchesAll(s.labelLow, tokens)
        ) {
          apiPrefix.push(symbolToItem(s));
        } else if (
          exact.length + navLabel.length + apiPrefix.length + navRest.length + apiRest.length < MAX_RESULTS &&
          matchesAll(combined, tokens)
        ) {
          apiRest.push(symbolToItem(s));
        }
      }
    }
  }

  const out: IndexedItem[] = [];
  const buckets = [exact, navLabel, apiPrefix, navRest, apiRest];
  for (let b = 0; b < buckets.length && out.length < MAX_RESULTS; b++) {
    const bucket = buckets[b];
    for (let i = 0; i < bucket.length && out.length < MAX_RESULTS; i++) {
      out.push(bucket[i]);
    }
  }
  return out;
}

export function CommandPalette() {
  const { paletteOpen, setPaletteOpen, setStageMode, requestPlayDemo } = useStore();
  const { navigate } = useRoute();
  const [query, setQuery] = useState("");
  const [selected, setSelected] = useState(0);
  const [symbols, setSymbols] = useState<readonly ApiSearchEntry[] | null>(() => getCachedSearchIndex());
  const [symbolsLoading, setSymbolsLoading] = useState(false);
  const [symbolsError, setSymbolsError] = useState(false);
  const dialogRef = useRef<HTMLDivElement | null>(null);
  const inputRef = useRef<HTMLInputElement | null>(null);
  const listRef = useRef<HTMLDivElement | null>(null);
  const prevFocusRef = useRef<HTMLElement | null>(null);
  const wasOpenRef = useRef(false);
  const scrollOnSelectRef = useRef(false);
  const listId = useId();

  const close = useCallback(() => {
    setPaletteOpen(false);
  }, [setPaletteOpen]);

  const runItem = useCallback(
    (item: IndexedItem) => {
      switch (item.action.kind) {
        case "route":
          navigate(item.action.to);
          break;
        case "external":
          window.open(item.action.href, "_blank", "noopener,noreferrer");
          break;
        case "play-demo":
          navigate("/");
          requestPlayDemo();
          break;
        case "compare-shaders":
          setStageMode("compare");
          navigate("/");
          break;
      }
      close();
    },
    [close, navigate, requestPlayDemo, setStageMode]
  );

  useEffect(() => {
    if (paletteOpen) {
      if (!wasOpenRef.current) {
        wasOpenRef.current = true;
        const active = document.activeElement;
        prevFocusRef.current =
          active instanceof HTMLElement && !dialogRef.current?.contains(active) ? active : null;
      }
      setQuery("");
      setSelected(0);
      setSymbolsError(false);
      scrollOnSelectRef.current = false;

      const focusInput = () => {
        inputRef.current?.focus();
        if (listRef.current) listRef.current.scrollTop = 0;
      };
      focusInput();
      const raf = requestAnimationFrame(focusInput);

      const onFocusIn = (e: FocusEvent) => {
        const dialog = dialogRef.current;
        if (!dialog) return;
        if (e.target instanceof Node && !dialog.contains(e.target)) {
          inputRef.current?.focus();
        }
      };

      document.addEventListener("focusin", onFocusIn);
      return () => {
        cancelAnimationFrame(raf);
        document.removeEventListener("focusin", onFocusIn);
      };
    }

    if (wasOpenRef.current) {
      wasOpenRef.current = false;
      const prev = prevFocusRef.current;
      prevFocusRef.current = null;
      if (prev && prev.isConnected) {
        prev.focus({ preventScroll: true });
      }
    }
  }, [paletteOpen]);

  const trimmed = query.trim();

  // Fetch lazy search-index.json only when the palette is open and query has >= 2 chars.
  useEffect(() => {
    if (!paletteOpen || trimmed.length < MIN_SYMBOL_QUERY) return;
    if (symbols !== null) return;
    const cached = getCachedSearchIndex();
    if (cached !== null) {
      setSymbols(cached);
      return;
    }
    let cancelled = false;
    setSymbolsLoading(true);
    setSymbolsError(false);
    loadSearchIndex()
      .then((entries) => {
        if (cancelled) return;
        setSymbols(entries);
        setSymbolsLoading(false);
      })
      .catch(() => {
        if (cancelled) return;
        setSymbolsLoading(false);
        setSymbolsError(true);
      });
    return () => {
      cancelled = true;
    };
  }, [paletteOpen, trimmed.length, symbols]);

  const filtered = useMemo(() => {
    if (!paletteOpen) return EMPTY_RESULTS;
    return runSearch(getBaseIndex(), symbols, query);
  }, [paletteOpen, symbols, query]);

  const safeSelected = filtered.length === 0 ? -1 : Math.min(selected, filtered.length - 1);
  const activeItem = safeSelected >= 0 ? filtered[safeSelected] : undefined;

  useEffect(() => {
    if (!paletteOpen || !scrollOnSelectRef.current || safeSelected < 0) return;
    scrollOnSelectRef.current = false;
    const el = document.getElementById(`${listId}-opt-${safeSelected}`);
    el?.scrollIntoView({ block: "nearest" });
  }, [paletteOpen, safeSelected, listId]);

  if (!paletteOpen) return null;

  const onKeyDown = (e: ReactKeyboardEvent<HTMLDivElement>) => {
    if (e.key === "Escape") {
      e.preventDefault();
      e.stopPropagation();
      e.nativeEvent.stopPropagation();
      close();
      return;
    }

    if (e.key === "Tab") {
      const dialog = dialogRef.current;
      if (!dialog) return;
      const focusables = Array.from(dialog.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR));
      if (focusables.length === 0) {
        e.preventDefault();
        inputRef.current?.focus();
        return;
      }
      const first = focusables[0];
      const last = focusables[focusables.length - 1];
      const active = document.activeElement;
      if (focusables.length === 1) {
        e.preventDefault();
        first.focus();
      } else if (e.shiftKey) {
        if (active === first || !dialog.contains(active)) {
          e.preventDefault();
          last.focus();
        }
      } else if (active === last || !dialog.contains(active)) {
        e.preventDefault();
        first.focus();
      }
      return;
    }

    if (e.key === "ArrowDown") {
      e.preventDefault();
      if (filtered.length === 0) return;
      scrollOnSelectRef.current = true;
      setSelected((s) => (s + 1) % filtered.length);
    } else if (e.key === "ArrowUp") {
      e.preventDefault();
      if (filtered.length === 0) return;
      scrollOnSelectRef.current = true;
      setSelected((s) => (s - 1 + filtered.length) % filtered.length);
    } else if (e.key === "Enter" && e.target === inputRef.current) {
      if (e.nativeEvent.isComposing || !activeItem) return;
      e.preventDefault();
      runItem(activeItem);
    }
  };

  return (
    <div
      className="cmd-scrim"
      onClick={(e) => {
        if (e.target === e.currentTarget) close();
      }}
      role="presentation"
    >
      <div
        ref={dialogRef}
        className="cmd-dialog"
        role="dialog"
        aria-modal="true"
        aria-label="Search"
        onClick={(e) => e.stopPropagation()}
        onKeyDown={onKeyDown}
      >
        <div className="cmd-input-row" style={{ flexShrink: 0 }}>
          <PxSearch size={12} className="cmd-search-icon" />
          <input
            ref={inputRef}
            type="text"
            role="combobox"
            aria-expanded={true}
            aria-controls={listId}
            aria-autocomplete="list"
            aria-activedescendant={activeItem ? `${listId}-opt-${safeSelected}` : undefined}
            aria-label="Search docs, packages, API symbols, or actions"
            autoComplete="off"
            spellCheck={false}
            className="cmd-input"
            placeholder="Search docs, API, or commands..."
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
              setSelected(0);
              scrollOnSelectRef.current = false;
              if (listRef.current) listRef.current.scrollTop = 0;
            }}
          />
          <button
            type="button"
            onClick={close}
            aria-label="Close search"
            style={{ display: "inline-flex", flexShrink: 0, borderRadius: "var(--r-2)" }}
          >
            <Keycap>Esc</Keycap>
          </button>
        </div>
        <div
          ref={listRef}
          id={listId}
          className="cmd-list"
          role="listbox"
          aria-label="Search results"
          style={{
            minHeight: LIST_HEIGHT,
            maxHeight: LIST_HEIGHT,
            gridTemplateColumns: "minmax(0, 1fr)",
            alignContent: filtered.length === 0 ? "center" : "start",
            gridAutoRows: "max-content",
            scrollbarGutter: "stable",
            overflowX: "hidden",
            overscrollBehavior: "contain",
          }}
        >
          {filtered.length === 0 ? (
            <div className="cmd-empty" role="status" style={{ overflowWrap: "anywhere" }}>
              {symbolsLoading
                ? "Loading API symbol index..."
                : `No matches for "${trimmed}".`}
            </div>
          ) : (
            <>
              {filtered.map((it, idx) => (
                <button
                  key={it.id}
                  id={`${listId}-opt-${idx}`}
                  type="button"
                  role="option"
                  tabIndex={-1}
                  className="cmd-item"
                  aria-selected={idx === safeSelected}
                  data-selected={idx === safeSelected}
                  onMouseMove={() => {
                    if (selected !== idx) {
                      scrollOnSelectRef.current = false;
                      setSelected(idx);
                    }
                  }}
                  onClick={() => runItem(it)}
                  style={{ width: "100%" }}
                >
                  <span className="cmd-item-label" style={{ minWidth: 0, flex: "1 1 auto" }}>
                    {it.label}
                  </span>
                  <span className="cmd-item-meta">
                    {it.hint && (
                      <span
                        className="mono cmd-item-hint"
                        style={{ maxWidth: 160, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}
                      >
                        {it.hint}
                      </span>
                    )}
                    <StatusTag>{it.group}</StatusTag>
                  </span>
                </button>
              ))}
              {symbolsLoading && trimmed.length >= MIN_SYMBOL_QUERY && (
                <div className="cmd-empty" role="status" style={{ padding: "10px 12px", fontSize: 12 }}>
                  Loading API symbol index...
                </div>
              )}
              {symbolsError && trimmed.length >= MIN_SYMBOL_QUERY && (
                <div className="cmd-empty" role="status" style={{ padding: "10px 12px", fontSize: 12 }}>
                  Symbol index unavailable; showing docs and packages.
                </div>
              )}
            </>
          )}
        </div>
      </div>
    </div>
  );
}
