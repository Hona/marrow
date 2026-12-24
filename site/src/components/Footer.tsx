import { Link } from "../lib/router";
import { LogoMark } from "./LogoMark";

export function Footer() {
  return (
    <footer className="footer">
      <div className="wrap footer-inner">
        <div className="footer-left">
          <LogoMark size={16} />
          <span className="footer-brand">Marrow</span>
          <span>MIT</span>
        </div>
        <nav className="footer-links" aria-label="Footer">
          <Link href="/mods/">Mods</Link>
          <Link href="/packs/">Packs</Link>
          <Link href="/shaders/">Shaders</Link>
          <Link href="/submit/">Submit</Link>
          <Link href="/docs/">Docs</Link>
          <Link href="/api/">API</Link>
          <Link href="/playground/">Playground</Link>
          <a href="https://discord.gg/HCqhJH6BFN" target="_blank" rel="noopener noreferrer">
            Discord
          </a>
          <a href="https://x.com/usemarrow" target="_blank" rel="noopener noreferrer">
            X
          </a>
          <a href="https://github.com/MarrowMC/marrow" target="_blank" rel="noopener noreferrer">
            GitHub
          </a>
          <a href="/llms.txt">llms.txt</a>
        </nav>
      </div>
    </footer>
  );
}
