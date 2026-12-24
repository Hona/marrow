import type { SVGProps } from "react";

type P = SVGProps<SVGSVGElement> & { size?: number };

const base = (size = 14) => ({
  width: size,
  height: size,
  viewBox: "0 0 16 16",
  fill: "none",
  stroke: "currentColor",
  strokeWidth: 1.5,
  strokeLinecap: "round" as const,
  strokeLinejoin: "round" as const,
  "aria-hidden": true as const,
});

export function IconCopy({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <rect x="5.5" y="5.5" width="8" height="8" rx="1.5" />
      <path d="M10.5 5.5V3.8A1.3 1.3 0 0 0 9.2 2.5H3.8A1.3 1.3 0 0 0 2.5 3.8v5.4a1.3 1.3 0 0 0 1.3 1.3h1.7" />
    </svg>
  );
}

export function IconCheck({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M3.2 8.4L6.4 11.6L12.8 4.8" />
    </svg>
  );
}

export function IconChevron({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M6 3.5L10.5 8L6 12.5" />
    </svg>
  );
}

export function IconSearch({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <circle cx="7" cy="7" r="4.5" />
      <path d="M10.5 10.5L13.5 13.5" />
    </svg>
  );
}

export function IconPlay({ size = 12, ...p }: P) {
  return (
    <svg {...base(size)} {...p} fill="currentColor" stroke="none">
      <path d="M4.2 2.8L12.8 8L4.2 13.2V2.8Z" />
    </svg>
  );
}

export function IconPause({ size = 12, ...p }: P) {
  return (
    <svg {...base(size)} {...p} fill="currentColor" stroke="none">
      <rect x="3.5" y="3" width="3" height="10" rx="0.8" />
      <rect x="9.5" y="3" width="3" height="10" rx="0.8" />
    </svg>
  );
}

export function IconVolume({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M2.5 6.2H5.2L8.5 3.4V12.6L5.2 9.8H2.5V6.2Z" />
      <path d="M11 5.6C11.9 6.3 12.4 7.1 12.4 8C12.4 8.9 11.9 9.7 11 10.4" />
    </svg>
  );
}

export function IconVolumeOff({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M2.5 6.2H5.2L8.5 3.4V12.6L5.2 9.8H2.5V6.2Z" />
      <path d="M11 6L14 10M14 6L11 10" />
    </svg>
  );
}

export function IconGrab({ size = 12, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M5.5 3.5v9M10.5 3.5v9" />
    </svg>
  );
}

export function IconArrowRight({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M3 8h10M9 4l4 4-4 4" />
    </svg>
  );
}

export function IconFilm({ size = 15, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <rect x="2" y="3.2" width="12" height="9.6" rx="1.6" />
      <path d="M6.8 6.1L10.3 8L6.8 9.9V6.1Z" fill="currentColor" stroke="none" />
    </svg>
  );
}

export function IconCamera({ size = 15, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M2.2 5.4A1.4 1.4 0 0 1 3.6 4h1.6l.9-1.4h3.8L10.8 4h1.6a1.4 1.4 0 0 1 1.4 1.4v6.2a1.4 1.4 0 0 1-1.4 1.4H3.6a1.4 1.4 0 0 1-1.4-1.4V5.4Z" />
      <circle cx="8" cy="8.4" r="2.2" />
    </svg>
  );
}

export function IconFolder({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M2.2 4.4A1.2 1.2 0 0 1 3.4 3.2h2.9l1.2 1.4h5.1a1.2 1.2 0 0 1 1.2 1.2v5.8a1.2 1.2 0 0 1-1.2 1.2H3.4a1.2 1.2 0 0 1-1.2-1.2V4.4Z" />
    </svg>
  );
}

export function IconFile({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M3.8 2.4h5.2l3.2 3.2v8a1 1 0 0 1-1 1H3.8a1 1 0 0 1-1-1V3.4a1 1 0 0 1 1-1Z" />
      <path d="M9 2.4v3.2h3.2" />
    </svg>
  );
}

export function IconMaximize({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M9.5 2.5h4v4M6.5 13.5h-4v-4M13.5 2.5L9 7M2.5 13.5L7 9" />
    </svg>
  );
}

export function IconMenu({ size = 15, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M2.5 4.5h11M2.5 8h11M2.5 11.5h11" />
    </svg>
  );
}
