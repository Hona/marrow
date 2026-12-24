/**
 * Lightweight zero-dependency syntax highlighter for Blood, shell, JSON, C, Java, GLSL, and TOML.
 */

type Role = "k" | "s" | "n" | "t" | "f" | "a" | "c" | "p";

const BLOOD_KEYWORDS =
  "namespace import use pub fn priv struct enum const type where test let loop while recur if else match continue break region return requires ensures inout view mut move self Self true false for in is as linear trait impl service layer extern shareable needs fails fail try catch provide assert quote suspends defer scope fork all race";
const BLOOD_SCALARS = "u8 u16 u32 u64 i8 i16 i32 i64 f32 f64 bool str";

const JAVA_KEYWORDS =
  "abstract assert boolean break byte case catch char class const continue default do double else enum extends final finally float for goto if implements import instanceof int interface long native new package private protected public record return sealed permits short static strictfp super switch synchronized this throw throws transient try var void volatile while yield true false null fun val object companion override suspend data when";

const GLSL_KEYWORDS =
  "attribute const uniform varying buffer shared coherent volatile restrict readonly writeonly layout centroid flat smooth noperspective patch sample invariant precise break continue do for while switch case default if else subroutine in out inout void true false discard return struct precision highp mediump lowp";

const GLSL_TYPES =
  "bool int uint float double atomic_uint vec2 vec3 vec4 dvec2 dvec3 dvec4 bvec2 bvec3 bvec4 ivec2 ivec3 ivec4 uvec2 uvec3 uvec4 mat2 mat3 mat4 mat2x2 mat2x3 mat2x4 mat3x2 mat3x3 mat3x4 mat4x2 mat4x3 mat4x4 dmat2 dmat3 dmat4 sampler1D sampler2D sampler3D samplerCube sampler2DRect sampler1DShadow sampler2DShadow samplerCubeShadow sampler2DArray sampler2DArrayShadow samplerBuffer isampler2D usampler2D image2D uimage2D iimage2D";

const GLSL_BUILTINS =
  "texture texture2D textureLod textureGrad textureSize texelFetch clamp mix dot cross normalize length distance reflect refract pow exp exp2 log log2 sqrt inversesqrt abs sign floor ceil fract mod min max step smoothstep sin cos tan asin acos atan fma dFdx dFdy fwidth EmitVertex EndPrimitive";

const BLOOD_RULES: [RegExp, Role | null][] = [
  [/\/\/[^\n]*/y, "c"],
  [/b?"(?:\\.|[^"\\\n])*"?/y, "s"],
  [/@[a-z_][a-z0-9_]*/y, "a"],
  [/#[0-9a-f]{6,64}\b/y, "n"],
  [/\b0x[\da-fA-F_]+(?:[ui](?:8|16|32|64))?\b|-?\b\d[\d_]*(?:\.\d+)?(?:e-?\d+)?(?:[ui](?:8|16|32|64)|f32|f64)?\b/y, "n"],
  [new RegExp(`\\b(?:${BLOOD_KEYWORDS.split(" ").join("|")})\\b`, "y"), "k"],
  [new RegExp(`\\b(?:${BLOOD_SCALARS.split(" ").join("|")})\\b`, "y"), "t"],
  [/\.[A-Z]\w*/y, "a"],
  [/[A-Z]\w*/y, "t"],
  [/[a-z_]\w*(?=\s*\()/y, "f"],
  [/[A-Za-z_]\w*/y, null],
  [/->|=>|::|<<|>>|[{}()[\];,<>=:|&.+*/%-]/y, "p"],
];

const SHELL_RULES: [RegExp, Role | null][] = [
  [/#[^\n]*/y, "c"],
  [/"(?:\\.|[^"\\\n])*"?|'(?:[^'\\\n]|\\.)*'?/y, "s"],
  [/--?[a-zA-Z0-9_-]+/y, "a"],
  [/(?:\.\\marrow\.exe|\.\/marrow)\b/y, "k"],
  [/\b(?:git|marrow|blood|curl|irm|iex|sh|brew|bun|npx|java|cd|cat|mkdir|export|set)\b/y, "k"],
  [/\b\d+(?:\.\d+)*\b/y, "n"],
  [/[|&;><=()]/y, "p"],
  [/[A-Za-z0-9_./\\:-]+/y, null],
];

const JSON_RULES: [RegExp, Role | null][] = [
  [/"(?:\\.|[^"\\\n])*"(?=\s*:)/y, "f"],
  [/"(?:\\.|[^"\\\n])*"/y, "s"],
  [/\b(?:true|false|null)\b/y, "k"],
  [/-?\b\d+(?:\.\d+)?\b/y, "n"],
  [/[{}[\]:,]/y, "p"],
];

const C_RULES: [RegExp, Role | null][] = [
  [/\/\/[^\n]*/y, "c"],
  [/"(?:\\.|[^"\\\n])*"?/y, "s"],
  [/\b(?:void|const|return|static|struct|typedef|extern|if|else|uint8_t|uint16_t|uint32_t|uint64_t|int32_t|int64_t|size_t|float|double|bool)\b/y, "k"],
  [/\b0x[\da-fA-F]+\b|\b\d+(?:\.\d+)?\b/y, "n"],
  [/[A-Z][A-Za-z0-9_]*/y, "t"],
  [/[a-z_]\w*(?=\s*\()/y, "f"],
  [/[A-Za-z_]\w*/y, null],
  [/->|[{}()[\];,<>=:|&.+*/%-]/y, "p"],
];

const JAVA_RULES: [RegExp, Role | null][] = [
  [/\/\*[\s\S]*?(?:\*\/|$)/y, "c"],
  [/\/\/[^\n]*/y, "c"],
  [/"""[\s\S]*?(?:"""|$)/y, "s"],
  [/"(?:\\.|[^"\\\n])*"?|'(?:\\.|[^'\\\n])*'?/y, "s"],
  [/@[A-Za-z_][A-Za-z0-9_.]*/y, "a"],
  [/\b0[xX][\da-fA-F_]+[lL]?\b|\b0[bB][01_]+[lL]?\b|\b\d[\d_]*(?:\.[\d_]+)?(?:[eE][+-]?\d+)?[fFdDlL]?\b/y, "n"],
  [new RegExp(`\\b(?:${JAVA_KEYWORDS.split(" ").join("|")})\\b`, "y"), "k"],
  [/[A-Z][A-Za-z0-9_]*/y, "t"],
  [/[a-z_][A-Za-z0-9_]*(?=\s*\()/y, "f"],
  [/[A-Za-z_][A-Za-z0-9_]*/y, null],
  [/->|::|<<|>>>|>>|&&|\|\||[!=<>]=|[{}()[\];,.<>=:|&.+*/%?!~^-]/y, "p"],
];

const GLSL_RULES: [RegExp, Role | null][] = [
  [/\/\*[\s\S]*?(?:\*\/|$)/y, "c"],
  [/\/\/[^\n]*/y, "c"],
  [/#[a-zA-Z_][a-zA-Z0-9_]*/y, "a"],
  [/"(?:\\.|[^"\\\n])*"?/y, "s"],
  [/\b0[xX][\da-fA-F]+[uU]?\b|\b(?:\d+\.\d*|\.\d+)(?:[eE][+-]?\d+)?[fF]?\b|\b\d+(?:[eE][+-]?\d+)?[uUfF]?\b/y, "n"],
  [new RegExp(`\\b(?:${GLSL_KEYWORDS.split(" ").join("|")})\\b`, "y"), "k"],
  [new RegExp(`\\b(?:${GLSL_TYPES.split(" ").join("|")})\\b`, "y"), "t"],
  [/\bgl_[A-Za-z0-9_]+\b/y, "a"],
  [new RegExp(`\\b(?:${GLSL_BUILTINS.split(" ").join("|")})\\b`, "y"), "f"],
  [/[A-Z][A-Za-z0-9_]*/y, "t"],
  [/[a-z_][A-Za-z0-9_]*(?=\s*\()/y, "f"],
  [/[A-Za-z_][A-Za-z0-9_]*/y, null],
  [/<<|>>|&&|\|\||[!=<>]=|[+\-*/%]=|\+\+|--|[{}()[\];,.<>=:|&.+*/%?!~^-]/y, "p"],
];

const TOML_RULES: [RegExp, Role | null][] = [
  [/#[^\n]*/y, "c"],
  [/"""[\s\S]*?(?:"""|$)|'''[\s\S]*?(?:'''|$)/y, "s"],
  [/^[ \t]*\[{1,2}[^\]\n,=]+\]{1,2}/my, "t"],
  [/(?:"(?:\\.|[^"\\\n])*"|'[^'\n]*'|[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)*)(?=[ \t]*=)/y, "f"],
  [/"(?:\\.|[^"\\\n])*"?|'[^'\n]*'?/y, "s"],
  [/\b(?:true|false)\b/y, "k"],
  [/\b\d{4}-\d{2}-\d{2}(?:[T ]\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})?)?\b/y, "n"],
  [/\b0x[\da-fA-F_]+\b|\b0o[0-7_]+\b|\b0b[01_]+\b|[+-]?\b(?:inf|nan)\b|[+-]?\b\d[\d_]*(?:\.[\d_]+)?(?:[eE][+-]?[\d_]+)?\b/y, "n"],
  [/[=[\]{},.]/y, "p"],
  [/[A-Za-z0-9_./:-]+/y, null],
];

const escapeHtml = (s: string) =>
  s
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");

const WS_RE = /\s+/y;
const BLOOD_CACHE_MAX = 4096;
const bloodCache = new Map<string, string>();

function runRules(code: string, rules: [RegExp, Role | null][]): string {
  const runs: { role: Role | null; text: string }[] = [];
  const push = (role: Role | null, text: string, isWs = false) => {
    const last = runs.length > 0 ? runs[runs.length - 1] : undefined;
    if (last && (last.role === role || (last.role && isWs))) {
      last.text += text;
    } else {
      runs.push({ role, text });
    }
  };
  let i = 0;
  outer: while (i < code.length) {
    const ch = code.charCodeAt(i);
    if (ch === 32 || ch === 10 || ch === 9 || ch === 13) {
      WS_RE.lastIndex = i;
      const wm = WS_RE.exec(code);
      if (wm) {
        push(null, wm[0], true);
        i += wm[0].length;
        continue;
      }
    }
    for (const [re, role] of rules) {
      re.lastIndex = i;
      const m = re.exec(code);
      if (m && m[0].length > 0) {
        push(role, m[0]);
        i += m[0].length;
        continue outer;
      }
    }
    push(null, code[i]!);
    i++;
  }
  return runs
    .map(({ role, text }) => {
      if (!role) return escapeHtml(text);
      const body = text.trimEnd();
      return `<span class="tk-${role}">${escapeHtml(body)}</span>${escapeHtml(text.slice(body.length))}`;
    })
    .join("");
}

export type CodeLang = "blood" | "shell" | "json" | "c" | "java" | "glsl" | "toml" | "text";

export function highlightCode(code: string, lang: CodeLang = "blood"): string {
  switch (lang) {
    case "blood":
      return runRules(code, BLOOD_RULES);
    case "shell":
      return runRules(code, SHELL_RULES);
    case "json":
      return runRules(code, JSON_RULES);
    case "c":
      return runRules(code, C_RULES);
    case "java":
      return runRules(code, JAVA_RULES);
    case "glsl":
      return runRules(code, GLSL_RULES);
    case "toml":
      return runRules(code, TOML_RULES);
    default:
      return escapeHtml(code);
  }
}

export function highlightBlood(code: string): string {
  if (code.length <= 2000) {
    const hit = bloodCache.get(code);
    if (hit !== undefined) return hit;
    const out = runRules(code, BLOOD_RULES);
    if (bloodCache.size >= BLOOD_CACHE_MAX) {
      const oldest = bloodCache.keys().next().value;
      if (oldest !== undefined) bloodCache.delete(oldest);
    }
    bloodCache.set(code, out);
    return out;
  }
  return runRules(code, BLOOD_RULES);
}

/** Splits flat highlighted token HTML into balanced per-line HTML strings. */
export function splitHighlightedLines(html: string): string[] {
  const rawLines = html.split("\n");
  let openTag: string | null = null;
  const tagRe = /<span class="tk-[a-z]">|<\/span>/g;
  return rawLines.map((line) => {
    const prefix = openTag ?? "";
    tagRe.lastIndex = 0;
    let match: RegExpExecArray | null;
    while ((match = tagRe.exec(line)) !== null) {
      openTag = match[0] === "</span>" ? null : match[0];
    }
    const suffix = openTag ? "</span>" : "";
    return prefix + line + suffix;
  });
}
