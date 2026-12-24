import { useEffect, useState } from "react";
import { resolveDocSlugLight as resolveDocSlug } from "../generated/docsMeta";
import { Link, useRoute } from "../lib/router";
import { useStore } from "../lib/store";
import { IconDiscord, IconGitHub, IconSearch, IconX } from "./Icons";
import { LogoMark } from "./LogoMark";

export function TopNav() {
  const { path } = useRoute();
  const { paletteOpen, setPaletteOpen } = useStore();
  const [shortcut, setShortcut] = useState("Ctrl K");

  useEffect(() => {
    if (typeof navigator !== "undefined" && /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent)) {
      setShortcut("⌘ K");
    }
  }, []);

  const cleanPath = path.split("?", 1)[0];
  const isHome = cleanPath === "/";
  const isDocsIndex = cleanPath === "/docs";
  const isDocsGuide =
    cleanPath.startsWith("/docs/") && Boolean(resolveDocSlug(cleanPath.slice("/docs/".length)));
  const isDocs = isDocsIndex || isDocsGuide;
  const docsCurrent = isDocsIndex ? "page" : isDocsGuide ? "location" : undefined;
  const isMods = cleanPath === "/mods" || cleanPath.startsWith("/mods/");
  const isPacks = cleanPath === "/packs" || cleanPath.startsWith("/packs/");
  const isShaders = cleanPath === "/shaders" || cleanPath.startsWith("/shaders/");
  const isApi = cleanPath === "/api";

  return (
    <header className="topnav">
      <div className="wrap topnav-inner">
        <Link
          href="/"
          className="brand-link"
          aria-label="Marrow home"
          aria-current={isHome ? "page" : undefined}
        >
          <LogoMark size={22} />
          <span>Marrow</span>
        </Link>

        <div className="nav-right" style={{ minWidth: 0 }}>
          <nav className="nav-links" aria-label="Primary" style={{ minWidth: 0 }}>
            <Link
              href="/mods/"
              className="nav-link"
              data-active={isMods || undefined}
              aria-current={cleanPath === "/mods" ? "page" : isMods ? "location" : undefined}
            >
              Mods
            </Link>
            <Link
              href="/packs/"
              className="nav-link"
              data-active={isPacks || undefined}
              aria-current={cleanPath === "/packs" ? "page" : isPacks ? "location" : undefined}
            >
              Packs
            </Link>
            <Link
              href="/shaders/"
              className="nav-link"
              data-active={isShaders || undefined}
              aria-current={cleanPath === "/shaders" ? "page" : isShaders ? "location" : undefined}
            >
              Shaders
            </Link>
            <Link
              href="/docs/"
              className="nav-link"
              data-active={isDocs || undefined}
              aria-current={docsCurrent}
            >
              Docs
            </Link>
            <Link
              href="/api/"
              className="nav-link"
              data-active={isApi || undefined}
              aria-current={isApi ? "page" : undefined}
            >
              API
            </Link>
            <a
              href="https://discord.gg/HCqhJH6BFN"
              target="_blank"
              rel="noopener noreferrer"
              className="nav-link nav-icon-link"
              aria-label="Discord"
              data-tooltip="Discord"
            >
              <IconDiscord size={15} />
            </a>
            <a
              href="https://x.com/usemarrow"
              target="_blank"
              rel="noopener noreferrer"
              className="nav-link nav-icon-link"
              aria-label="X"
              data-tooltip="X"
            >
              <IconX size={14} />
            </a>
            <a
              href="https://github.com/MarrowMC/marrow"
              target="_blank"
              rel="noopener noreferrer"
              className="nav-link nav-icon-link"
              aria-label="GitHub"
              data-tooltip="GitHub"
            >
              <IconGitHub size={15} />
            </a>
          </nav>

          <button
            type="button"
            className="nav-search"
            onClick={() => setPaletteOpen(true)}
            aria-label="Search"
            aria-keyshortcuts="Control+K Meta+K"
            aria-haspopup="dialog"
            aria-expanded={paletteOpen}
            title={`Search (${shortcut})`}
            style={{ flexShrink: 0 }}
          >
            <IconSearch size={14} />
            <span className="nav-search-label">Search</span>
            <span className="nav-search-key" aria-hidden="true">{shortcut}</span>
          </button>
        </div>
      </div>
    </header>
  );
}
