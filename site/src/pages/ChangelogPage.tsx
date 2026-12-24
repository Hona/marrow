import { Fragment, useEffect, useState, type ReactNode } from "react";
import { PxArrowRight, PxChevronRight } from "../components/PixelIcons";
import {
  LATEST_STABLE,
  RELEASES_PAGE_URL,
  formatReleaseDate,
  type ChangelogEntry,
  type ChangelogSection,
} from "../data/releaseData";
import { CHANGELOG_ENTRIES } from "../generated/changelog";

const CHANGELOG_LIST: readonly ChangelogEntry[] = CHANGELOG_ENTRIES as unknown as readonly ChangelogEntry[];

/** Replaced on the client by vite.config.ts to preload the lazy chunk. */
export function preloadChangelogPage(): void {}
import { Link, useRoute } from "../lib/router";

const TOKEN_RE = /(\[[^\]]+\]\([^)]+\)|\*\*[^*]+\*\*|`[^`]+`)/g;
const TRAILING_CITE_RE = /^(.*?)(?:\s+(\((?:\[[^\]]+\]\([^)]+\)(?:,\s*)?)+\)|\[[0-9a-f]{7,8}\]\([^)]+\)))$/;

function renderInline(text: string): ReactNode {
  const parts = text.split(TOKEN_RE);
  return parts.map((part, i) => {
    if (!part) return null;
    if (part.startsWith("[")) {
      const m = part.match(/^\[([^\]]+)\]\(([^)]+)\)$/);
      if (m) {
        const label = m[1].replace(/^`([^`]+)`$/, "$1");
        const href = m[2];
        const external = /^https?:\/\//.test(href);
        if (external) {
          return (
            <a key={i} href={href} target="_blank" rel="noopener noreferrer">
              {label}
            </a>
          );
        }
        return (
          <Link key={i} href={href}>
            {label}
          </Link>
        );
      }
    }
    if (part.length >= 4 && part.startsWith("**") && part.endsWith("**")) {
      return <strong key={i}>{renderInline(part.slice(2, -2))}</strong>;
    }
    if (part.length >= 2 && part.startsWith("`") && part.endsWith("`")) {
      return <code key={i}>{part.slice(1, -1)}</code>;
    }
    return <Fragment key={i}>{part}</Fragment>;
  });
}

function renderBullet(text: string): ReactNode {
  const m = text.match(TRAILING_CITE_RE);
  if (!m) return renderInline(text);
  const body = m[1];
  const citeRaw = m[2].startsWith("(") && m[2].endsWith(")") ? m[2].slice(1, -1) : m[2];
  return (
    <>
      {renderInline(body)}{" "}
      <span className="cl-cite">{renderInline(citeRaw)}</span>
    </>
  );
}

function isLeadSection(heading: string): boolean {
  const low = heading.toLowerCase();
  return low === "highlights" || low === "breaking changes";
}

function countSectionItems(sections: readonly ChangelogSection[]): number {
  let n = 0;
  for (const s of sections) {
    n += s.items.length;
    for (const g of s.groups) n += g.items.length;
  }
  return n;
}

function SectionBlock({ section }: { section: ChangelogSection }) {
  const low = section.heading.toLowerCase();
  const isHighlights = low === "highlights";
  const isBreaking = low === "breaking changes";
  const cls = isBreaking ? "cl-sec is-breaking" : isHighlights ? "cl-sec is-highlights" : "cl-sec";

  return (
    <section className={cls}>
      <h3 className="cl-h3">{section.heading}</h3>
      {section.items.length > 0 && (
        <ul className="cl-list">
          {section.items.map((item, i) => (
            <li key={i}>{renderBullet(item)}</li>
          ))}
        </ul>
      )}
      {section.groups.map((grp) => (
        <div key={grp.heading} className="cl-group">
          <h4 className="cl-h4">{grp.heading}</h4>
          <ul className="cl-list">
            {grp.items.map((item, i) => (
              <li key={i}>{renderBullet(item)}</li>
            ))}
          </ul>
        </div>
      ))}
    </section>
  );
}

function EntryArticle({
  entry,
  isLatest,
  defaultExpanded,
  forceOpen,
}: {
  entry: ChangelogEntry;
  isLatest: boolean;
  defaultExpanded: boolean;
  forceOpen: boolean;
}) {
  const [expanded, setExpanded] = useState(defaultExpanded);

  useEffect(() => {
    if (forceOpen) setExpanded(true);
  }, [forceOpen]);

  const lead = entry.sections.filter((s) => isLeadSection(s.heading));
  const rest = entry.sections.filter((s) => !isLeadSection(s.heading));
  const canFold = !defaultExpanded && lead.length > 0 && rest.length > 0;
  const restCount = canFold ? countSectionItems(rest) : 0;
  const releaseUrl = entry.tag ? `${RELEASES_PAGE_URL}/tag/${encodeURIComponent(entry.tag)}` : null;

  return (
    <article className="cl-entry" id={entry.id}>
      {entry.legacyAnchor !== entry.id && <span id={entry.legacyAnchor} className="cl-anchor-alias" aria-hidden="true" />}

      <aside className="cl-rail">
        {entry.tag ? (
          <div className="cl-rail-ver">
            <h2 className="cl-ver">
              <a href={`#${entry.id}`}>{entry.tag}</a>
            </h2>
            {isLatest && (
              <span className="dl-badge" data-tone="ok">
                Latest
              </span>
            )}
          </div>
        ) : null}
        <time className="cl-date" dateTime={entry.date}>
          {formatReleaseDate(entry.date)}
        </time>
        {releaseUrl && (
          <div className="cl-rail-links">
            <a href={releaseUrl} target="_blank" rel="noopener noreferrer">
              GitHub release
            </a>
          </div>
        )}
      </aside>

      <div className="cl-body">
        {!entry.tag && (
          <h2 className="cl-title">
            <a href={`#${entry.id}`}>{entry.title}</a>
          </h2>
        )}

        {entry.intro.map((p, i) => (
          <p key={i} className="cl-intro">
            {renderBullet(p)}
          </p>
        ))}

        {lead.map((s) => (
          <SectionBlock key={s.heading} section={s} />
        ))}

        {canFold ? (
          <>
            <button
              type="button"
              className="cl-toggle"
              aria-expanded={expanded}
              onClick={() => setExpanded((v) => !v)}
            >
              <PxChevronRight size={10} className={expanded ? "is-open" : undefined} />
              <span>{expanded ? "Hide detailed notes" : `Show all ${restCount} changes`}</span>
            </button>
            <div className="cl-rest" hidden={!expanded}>
              {rest.map((s) => (
                <SectionBlock key={s.heading} section={s} />
              ))}
            </div>
          </>
        ) : (
          rest.map((s) => <SectionBlock key={s.heading} section={s} />)
        )}

        {entry.compareUrl && (
          <p className="cl-compare">
            <a href={entry.compareUrl} target="_blank" rel="noopener noreferrer" className="dl-more-link">
              <span>Compare commits</span>
              <PxArrowRight size={10} />
            </a>
          </p>
        )}
      </div>
    </article>
  );
}

export function ChangelogPage() {
  const { hash } = useRoute();
  const target = hash.startsWith("#") ? decodeURIComponent(hash.slice(1)) : "";

  return (
    <div className="cat-shell">
      <div className="cat-page cl-page">
        <header className="cl-head">
          <div>
            <h1 className="cat-title">Changelog</h1>
            <p className="cat-sub">New releases and updates to Marrow.</p>
          </div>
          <Link href="/download/" className="mc-btn mc-btn-sm">
            Download
          </Link>
        </header>

        <div className="cl-feed">
          {CHANGELOG_LIST.map((entry, idx) => (
            <EntryArticle
              key={entry.id}
              entry={entry}
              isLatest={Boolean(entry.tag && LATEST_STABLE?.tag === entry.tag)}
              defaultExpanded={idx === 0}
              forceOpen={target === entry.id || target === entry.legacyAnchor}
            />
          ))}
        </div>
      </div>
    </div>
  );
}
