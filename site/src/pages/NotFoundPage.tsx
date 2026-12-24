import { Link } from "../lib/router";

export function NotFoundPage() {
  return (
    <div className="cat-shell" style={{ display: "grid", placeItems: "center" }}>
      <div className="wrap notfound">
        <span className="mono notfound-code">404</span>
        <h1>Page not found.</h1>
        <p>The page you&apos;re looking for doesn&apos;t exist.</p>
        <div className="notfound-actions">
          <Link href="/" className="btn btn-primary">Back home</Link>
          <Link href="/mods/" className="btn">Browse mods</Link>
        </div>
      </div>
    </div>
  );
}
