/** Crisp integer-grid pixel-art icons (shape-rendering: crispEdges). */

type PxProps = { size?: number; className?: string };

function cx(extra?: string): string {
  return extra ? `mc-px-icon ${extra}` : "mc-px-icon";
}

export function PxSearch({ size = 14, className }: PxProps) {
  return (
    <svg className={cx(className)} width={size} height={size} viewBox="0 0 12 12" fill="currentColor" aria-hidden="true">
      <path d="M3 1h4v1H3zm-1 1h1v1H2zm5 0h1v1H7zM1 3h1v4H1zm7 0h1v4H8zM2 7h1v1H2zm5 0h1v1H7zM3 8h4v1H3zm5 0h1v1H8zm1 1h1v1H9zm1 1h1v1h-1z" />
    </svg>
  );
}

export function PxCheck({ size = 12, className }: PxProps) {
  return (
    <svg className={cx(className)} width={size} height={size} viewBox="0 0 10 10" fill="currentColor" aria-hidden="true">
      <path d="M8 2h1v2H8zM7 3h1v2H7zM6 4h1v2H6zM5 5h1v2H5zM4 6h1v2H4zM3 5h1v2H3zM2 4h1v2H2zM1 4h1v1H1z" />
    </svg>
  );
}

export function PxCopy({ size = 14, className }: PxProps) {
  return (
    <svg className={cx(className)} width={size} height={size} viewBox="0 0 12 12" fill="currentColor" aria-hidden="true">
      <path d="M2 1h6v1H2zm0 1h1v6H2zm2 2h6v1H4zm0 1h1v5H4zm5 0h1v5H9zm-5 5h6v1H4z" />
    </svg>
  );
}

export function PxClose({ size = 12, className }: PxProps) {
  return (
    <svg className={cx(className)} width={size} height={size} viewBox="0 0 10 10" fill="currentColor" aria-hidden="true">
      <path d="M1 1h2v2H1zm6 0h2v2H7zM3 3h4v4H3zM1 7h2v2H1zm6 0h2v2H7z" />
    </svg>
  );
}

export function PxMenu({ size = 12, className }: PxProps) {
  return (
    <svg className={cx(className)} width={size} height={size} viewBox="0 0 12 12" fill="currentColor" aria-hidden="true">
      <path d="M1 1h10v2H1zm0 4h10v2H1zm0 4h10v2H1z" />
    </svg>
  );
}

export function PxChevronRight({ size = 10, className }: PxProps) {
  return (
    <svg className={cx(className)} width={size} height={size} viewBox="0 0 10 10" fill="currentColor" aria-hidden="true">
      <path d="M3 1h2v2H3zm1 2h2v1H4zm1 1h2v2H5zM4 6h2v1H4zM3 7h2v2H3z" />
    </svg>
  );
}

export function PxPlay({ size = 12, className }: PxProps) {
  return (
    <svg className={cx(className)} width={size} height={size} viewBox="0 0 10 10" fill="currentColor" aria-hidden="true">
      <path d="M2 1h2v8H2zm2 1h2v6H4zm2 1h1v4H6zm1 1h1v2H7z" />
    </svg>
  );
}

export function PxBook({ size = 48, className }: PxProps) {
  return (
    <svg className={cx(className)} width={size} height={size} viewBox="0 0 16 16" aria-hidden="true">
      <rect x="3" y="2" width="10" height="12" fill="#08090b" />
      <rect x="4" y="3" width="2" height="10" fill="#5e3a28" />
      <rect x="6" y="3" width="6" height="9" fill="#8b5a3c" />
      <rect x="6" y="3" width="6" height="1" fill="#a87250" />
      <rect x="5" y="12" width="7" height="1" fill="#d9d4c7" />
      <rect x="7" y="5" width="4" height="1" fill="#d9d4c7" />
      <rect x="7" y="7" width="3" height="1" fill="#c2bcad" />
      <rect x="4" y="5" width="1" height="1" fill="#c79b3b" />
      <rect x="4" y="10" width="1" height="1" fill="#c79b3b" />
    </svg>
  );
}

export function PxArrowRight({ size = 12, className }: PxProps) {
  return (
    <svg className={cx(className)} width={size} height={size} viewBox="0 0 10 10" fill="currentColor" aria-hidden="true">
      <path d="M1 4h6v2H1zm4-2h1v1H5zm1 1h1v1H6zm1 1h2v2H7zM6 6h1v1H6zM5 7h1v1H5z" />
    </svg>
  );
}
