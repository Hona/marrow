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

export function IconDiscord({ size = 15, ...p }: P) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="currentColor" aria-hidden="true" {...p}>
      <path d="M20.317 4.37a19.79 19.79 0 0 0-4.885-1.515.074.074 0 0 0-.079.037c-.21.375-.444.864-.608 1.25a18.27 18.27 0 0 0-5.487 0 12.64 12.64 0 0 0-.617-1.25.077.077 0 0 0-.079-.037A19.74 19.74 0 0 0 3.677 4.37a.07.07 0 0 0-.032.027C.533 9.046-.32 13.58.099 18.057a.082.082 0 0 0 .031.057 19.9 19.9 0 0 0 5.993 3.03.078.078 0 0 0 .084-.028c.462-.63.874-1.295 1.226-1.994a.076.076 0 0 0-.041-.106 13.11 13.11 0 0 1-1.872-.892.077.077 0 0 1-.008-.128c.126-.094.252-.192.372-.291a.074.074 0 0 1 .077-.01c3.928 1.793 8.18 1.793 12.061 0a.074.074 0 0 1 .078.01c.12.099.246.197.373.291a.077.077 0 0 1-.006.128 12.3 12.3 0 0 1-1.873.892.077.077 0 0 0-.041.107c.36.698.772 1.362 1.225 1.993a.076.076 0 0 0 .084.028 19.84 19.84 0 0 0 6.002-3.03.077.077 0 0 0 .032-.054c.5-5.177-.838-9.674-3.549-13.66a.061.061 0 0 0-.031-.028ZM8.02 15.33c-1.183 0-2.157-1.085-2.157-2.419 0-1.333.956-2.419 2.157-2.419 1.21 0 2.176 1.096 2.157 2.42 0 1.333-.956 2.418-2.157 2.418Zm7.975 0c-1.183 0-2.157-1.085-2.157-2.419 0-1.333.955-2.419 2.157-2.419 1.21 0 2.176 1.096 2.157 2.42 0 1.333-.946 2.418-2.157 2.418Z" />
    </svg>
  );
}

export function IconGitHub({ size = 15, ...p }: P) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="currentColor" aria-hidden="true" {...p}>
      <path d="M12 .5C5.649.5.5 5.649.5 12c0 5.084 3.292 9.396 7.86 10.917.575.106.785-.25.785-.555 0-.273-.01-.997-.016-1.956-3.197.695-3.872-1.541-3.872-1.541-.523-1.328-1.277-1.682-1.277-1.682-1.044-.714.079-.7.079-.7 1.154.082 1.762 1.185 1.762 1.185 1.026 1.758 2.692 1.25 3.348.956.104-.743.402-1.25.73-1.537-2.552-.29-5.236-1.276-5.236-5.68 0-1.255.448-2.281 1.183-3.085-.118-.29-.513-1.459.113-3.042 0 0 .965-.309 3.162 1.179a10.99 10.99 0 0 1 5.758 0c2.195-1.488 3.159-1.179 3.159-1.179.627 1.583.232 2.752.114 3.042.737.804 1.182 1.83 1.182 3.085 0 4.415-2.688 5.387-5.249 5.671.413.356.78 1.058.78 2.132 0 1.54-.014 2.781-.014 3.159 0 .308.208.666.791.554C20.212 21.392 23.5 17.082 23.5 12 23.5 5.649 18.351.5 12 .5Z" />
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
