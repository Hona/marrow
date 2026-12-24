import { useEffect, useState } from "react";
import { Link, useRoute } from "../lib/router";
import { useStore } from "../lib/store";
import { IconDiscord, IconGitHub, IconX } from "./Icons";
import { LogoMark } from "./LogoMark";
import { PxClose, PxMenu, PxSearch } from "./PixelIcons";

export function TopNav() {
  const { path } = useRoute();
  const { paletteOpen, setPaletteOpen } = useStore();
  const [shortcut, setShortcut] = useState("Ctrl K");
  const [menuOpen, setMenuOpen] = useState(false);

  useEffect(() => {
    if (typeof navigator !== "undefined" && /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent)) {
      setShortcut("⌘ K");
    }
  }, []);

  useEffect(() => {
    setMenuOpen(false);
  }, [path]);

  useEffect(() => {
    if (!menuOpen) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setMenuOpen(false);
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [menuOpen]);

  const cleanPath = path.split("?", 1)[0];
  const isHome = cleanPath === "/";
  const isMods = cleanPath === "/mods" || cleanPath.startsWith("/mods/");
  const isPacks = cleanPath === "/packs" || cleanPath.startsWith("/packs/");
  const isShaders = cleanPath === "/shaders" || cleanPath.startsWith("/shaders/");
  const isDocs = cleanPath === "/docs" || cleanPath.startsWith("/docs/");
  const isApi = cleanPath === "/api";

  return (
    <header className="topnav" data-menu-open={menuOpen || undefined}>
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
          <nav
            id="primary-nav"
            className="nav-links"
            aria-label="Primary"
            data-open={menuOpen || undefined}
            style={{ minWidth: 0 }}
          >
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
              aria-current={cleanPath === "/docs" ? "page" : isDocs ? "location" : undefined}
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
            <div className="nav-social">
              <a
                href="https://discord.gg/Pjcg2AEC5M"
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
            </div>
          </nav>

          <button
            type="button"
            className="nav-search"
            data-do={isDocs ? "search" : undefined}
            onClick={() => {
              setMenuOpen(false);
              setPaletteOpen(true);
            }}
            aria-label="Search"
            aria-keyshortcuts="Control+K Meta+K"
            aria-haspopup="dialog"
            aria-expanded={paletteOpen}
            title={`Search (${shortcut})`}
            style={{ flexShrink: 0 }}
          >
            <PxSearch size={12} />
            <span className="nav-search-label">Search</span>
            <span className="nav-search-key" aria-hidden="true">{shortcut}</span>
          </button>

          <button
            type="button"
            className="nav-menu-btn"
            onClick={() => setMenuOpen((v) => !v)}
            aria-label={menuOpen ? "Close menu" : "Open menu"}
            aria-expanded={menuOpen}
            aria-controls="primary-nav"
          >
            {menuOpen ? <PxClose size={10} /> : <PxMenu size={12} />}
          </button>
        </div>
      </div>

      {menuOpen && (
        <div
          className="nav-menu-scrim"
          role="presentation"
          onClick={() => setMenuOpen(false)}
        />
      )}
    </header>
  );
}
