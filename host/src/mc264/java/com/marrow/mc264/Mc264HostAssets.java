package com.marrow.mc264;

import com.marrow.hostcore.HostAssetsCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.LanguageManager;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.locale.DeprecatedTranslationsInfo;
import net.minecraft.locale.Language;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * Client-only publisher for active Minecraft {@code 26.4.1} translations ({@code MLC2} v2) and
 * GUI/fluid sprite PNGs ({@code MSPR} v1) sourced directly from {@link ResourceManager} with zero
 * reflection.
 *
 * <p>Never reference this class from dedicated-server execution paths.
 */
final class Mc264HostAssets {
    private static final Object LOCK = new Object();
    private static Language lastLanguage;
    private static String lastLocaleCode;
    private static boolean localeDirty = true;
    private static boolean spritesDirty = true;
    private static boolean spritesPublished;
    private static int spriteEpoch;

    private Mc264HostAssets() {
    }

    /** Clears cached publish markers across adapter reset or shutdown. */
    static void reset() {
        synchronized (LOCK) {
            lastLanguage = null;
            lastLocaleCode = null;
            localeDirty = true;
            spritesDirty = true;
            spritesPublished = false;
        }
    }

    /** Marks both locale and sprite bundles dirty after a client resource reload completes. */
    static void onResourceLoadFinished(Mc264Adapter ad, Minecraft mc) {
        synchronized (LOCK) {
            localeDirty = true;
            spritesDirty = true;
        }
        sync(ad, mc, true);
    }

    /** Lightweight per-client-tick check for initial publish and language-instance changes. */
    static void onClientTick(Mc264Adapter ad, Minecraft mc) {
        sync(ad, mc, false);
    }

    private static void sync(Mc264Adapter ad, Minecraft mc, boolean fromReload) {
        if (ad == null || mc == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || rt.isDedicatedServer() || !rt.isInitialized()) {
            return;
        }
        if (!fromReload && !mc.isGameLoadFinished()) {
            return;
        }
        Language lang = Language.getInstance();
        LanguageManager lm = mc.getLanguageManager();
        String selected = lm != null && lm.getSelected() != null ? lm.getSelected() : Language.DEFAULT;
        boolean needLocale;
        boolean needSprites;
        int nextEpoch = 0;
        synchronized (LOCK) {
            needLocale = localeDirty || lang != lastLanguage || !selected.equals(lastLocaleCode);
            needSprites = spritesDirty || !spritesPublished;
            if (needSprites) {
                spriteEpoch++;
                if (spriteEpoch == 0) {
                    spriteEpoch = 1;
                }
                nextEpoch = spriteEpoch;
            }
        }
        if (needLocale) {
            if (publishClientLocale(rt, mc, lang, selected)) {
                synchronized (LOCK) {
                    lastLanguage = lang;
                    lastLocaleCode = selected;
                    localeDirty = false;
                }
            }
        }
        if (needSprites) {
            if (publishClientSprites(rt, mc, nextEpoch)) {
                synchronized (LOCK) {
                    spritesDirty = false;
                    spritesPublished = true;
                }
            }
        }
    }

    private static boolean publishClientLocale(
        HostCoreRuntime rt,
        Minecraft mc,
        Language lang,
        String selected
    ) {
        ResourceManager rm = mc.getResourceManager();
        if (rm == null || lang == null) {
            return false;
        }
        String tag = HostAssetsCodec.normalizeLocaleTag(selected);
        if (tag == null) {
            rt.diagnostics().warn(
                "HOST_LOCALE_BAD_TAG",
                "Unsupported locale code '" + selected + "'; publishing under en_us tag"
            );
            tag = HostAssetsCodec.DEFAULT_LOCALE;
        }
        List<String> codes = Language.DEFAULT.equals(selected)
            ? List.of(Language.DEFAULT)
            : List.of(Language.DEFAULT, selected);
        HashMap<String, String> raw = new HashMap<>(8192);
        for (String code : codes) {
            String rel = String.format(Locale.ROOT, "lang/%s.json", code);
            for (String ns : rm.getNamespaces()) {
                Identifier id = Identifier.tryBuild(ns, rel);
                if (id == null) {
                    continue;
                }
                List<Resource> stack = rm.getResourceStack(id);
                for (Resource res : stack) {
                    try (InputStream in = res.open()) {
                        Language.loadFromJson(in, raw::put);
                    } catch (IOException | RuntimeException ex) {
                        rt.diagnostics().warn(
                            "HOST_LOCALE_READ",
                            "Skipped unreadable language file " + id + " from " + res.sourcePackId() + ": " + ex
                        );
                    }
                }
            }
        }
        if (raw.isEmpty()) {
            try (InputStream in = Language.class.getResourceAsStream("/assets/minecraft/lang/en_us.json")) {
                if (in != null) {
                    Language.loadFromJson(in, raw::put);
                }
            } catch (IOException | RuntimeException ex) {
                rt.diagnostics().warn("HOST_LOCALE_READ", "Failed reading default en_us.json: " + ex);
            }
        }
        DeprecatedTranslationsInfo.loadFromDefaultResource().applyToMap(raw);
        // Resolve every collected key through the live Language instance so non-replaceable
        // prefixes and pack precedence match ClientLanguage/I18n without reflection.
        HashMap<String, String> resolved = new HashMap<>(raw.size() + 16);
        for (Map.Entry<String, String> e : raw.entrySet()) {
            String key = e.getKey();
            if (lang.has(key)) {
                resolved.put(key, lang.getOrDefault(key));
            }
        }
        byte[] mlc2 = HostAssetsCodec.encodeMlc2SingleLocale(tag, resolved);
        if (mlc2 == null) {
            rt.diagnostics().warn(
                "HOST_LOCALE_TOO_LARGE",
                "Skipped publishing host locale '" + tag + "' (" + resolved.size() + " keys exceed 16 MiB)"
            );
            return true;
        }
        return rt.publishHostLocaleRegion(mlc2);
    }

    private static boolean publishClientSprites(HostCoreRuntime rt, Minecraft mc, int epoch) {
        ResourceManager rm = mc.getResourceManager();
        if (rm == null) {
            return false;
        }
        HostAssetsCodec.SpriteBundleBuilder builder =
            new HostAssetsCodec.SpriteBundleBuilder(epoch, HostAssetsCodec.MSPR_MAX_BYTES);
        int[] skippedOversize = new int[1];

        // Priority 1: GUI atlas sprites across all namespaces (HUD hearts, food, armor, widgets).
        appendResources(rt, builder, skippedOversize,
            rm.listResources("textures/gui/sprites", id -> id.getPath().endsWith(".png")));
        // Priority 2: fluid still/flow block textures across all namespaces (first frame).
        appendResources(rt, builder, skippedOversize,
            rm.listResources("textures/block", id -> HostAssetsCodec.isAnimatedFluidPath(id.getPath())));
        // Priority 2b: explicit MFLX still_tex/flow_tex sprites with custom names (first frame).
        appendResources(rt, builder, skippedOversize,
            collectMflxFluidSprites(rt.fluidDefs(), rm), HostAssetsCodec.MSPR_FLAG_FIRST_FRAME);
        // Priority 3: dedicated fluid textures across all namespaces.
        appendResources(rt, builder, skippedOversize,
            rm.listResources("textures/fluid", id -> id.getPath().endsWith(".png")));
        // Priority 3b: mob effect icons across all namespaces (aliased as <ns>:mob_effect/<name>).
        appendResources(rt, builder, skippedOversize,
            rm.listResources("textures/mob_effect", id -> id.getPath().endsWith(".png")));
        // Priority 4: remaining vanilla GUI sheets (excluding large title panorama backdrops).
        appendResources(rt, builder, skippedOversize,
            rm.listResources("textures/gui", id ->
                "minecraft".equals(id.getNamespace())
                    && id.getPath().endsWith(".png")
                    && !id.getPath().startsWith("textures/gui/sprites/")
                    && !id.getPath().startsWith("textures/gui/title/background/")));

        int totalSkipped = builder.skippedOverBudget() + skippedOversize[0];
        if (totalSkipped > 0) {
            rt.diagnostics().warn(
                "HOST_SPRITES_BUDGET",
                "Skipped " + totalSkipped + " oversized host sprite PNG(s) while building MSPR epoch=" + epoch
            );
        }
        Mc264HudPhases.markSpriteIndexDirty();
        return rt.publishHostSpritesRegion(builder.build());
    }

    /** Collects non-empty {@code MFLX} {@code still_tex}/{@code flow_tex} sprite IDs as {@code ns:textures/...png}. */
    static List<String> mflxFluidTextureIds(McntDefs.FluidDef[] defs) {
        if (defs == null || defs.length == 0) {
            return List.of();
        }
        ArrayList<String> out = new ArrayList<>();
        for (McntDefs.FluidDef fd : defs) {
            if (fd == null || fd.extras() == null) {
                continue;
            }
            addMflxTextureId(out, fd.extras().stillTex());
            addMflxTextureId(out, fd.extras().flowTex());
        }
        return out;
    }

    private static void addMflxTextureId(List<String> out, String spriteId) {
        if (spriteId == null || spriteId.isEmpty()) {
            return;
        }
        int colon = spriteId.indexOf(':');
        if (colon <= 0 || colon + 1 >= spriteId.length()) {
            return;
        }
        String ns = spriteId.substring(0, colon);
        String texPath = HostAssetsCodec.spritePathToTexturePath(spriteId.substring(colon + 1));
        if (texPath != null) {
            out.add(ns + ":" + texPath);
        }
    }

    private static Map<Identifier, Resource> collectMflxFluidSprites(
        McntDefs.FluidDef[] defs,
        ResourceManager rm
    ) {
        List<String> ids = mflxFluidTextureIds(defs);
        if (ids.isEmpty() || rm == null) {
            return Map.of();
        }
        HashMap<Identifier, Resource> found = new HashMap<>();
        for (String raw : ids) {
            Identifier id = Identifier.tryParse(raw);
            if (id == null || found.containsKey(id)) {
                continue;
            }
            Optional<Resource> res = rm.getResource(id);
            if (res.isPresent()) {
                found.put(id, res.get());
            }
        }
        return found;
    }

    private static void appendResources(
        HostCoreRuntime rt,
        HostAssetsCodec.SpriteBundleBuilder builder,
        int[] skippedOversize,
        Map<Identifier, Resource> found
    ) {
        appendResources(rt, builder, skippedOversize, found, 0);
    }

    private static void appendResources(
        HostCoreRuntime rt,
        HostAssetsCodec.SpriteBundleBuilder builder,
        int[] skippedOversize,
        Map<Identifier, Resource> found,
        int extraFlags
    ) {
        if (found == null || found.isEmpty()) {
            return;
        }
        ArrayList<Map.Entry<Identifier, Resource>> ordered = new ArrayList<>(found.entrySet());
        ordered.sort(Comparator.comparing(e -> e.getKey().toString()));
        for (Map.Entry<Identifier, Resource> entry : ordered) {
            Identifier id = entry.getKey();
            Resource res = entry.getValue();
            if (id == null || res == null) {
                continue;
            }
            byte[] bytes;
            try (InputStream in = res.open()) {
                bytes = readBounded(in, HostAssetsCodec.MSPR_MAX_PNG_BYTES);
            } catch (IOException | RuntimeException ex) {
                rt.diagnostics().warn(
                    "HOST_SPRITE_READ",
                    "Skipped unreadable sprite " + id + " from " + res.sourcePackId() + ": " + ex
                );
                continue;
            }
            if (bytes == null) {
                skippedOversize[0]++;
                continue;
            }
            if (bytes.length == 0) {
                continue;
            }
            int flags = extraFlags;
            int frameW = 0;
            int frameH = 0;
            String path = id.getPath();
            if (HostAssetsCodec.isAnimatedFluidPath(path)) {
                flags |= HostAssetsCodec.MSPR_FLAG_FIRST_FRAME;
            }
            int animDims = readAnimatedFrameDims(res, bytes);
            if (animDims != 0) {
                flags |= HostAssetsCodec.MSPR_FLAG_FIRST_FRAME;
                frameW = animDims & 0xFFFF;
                frameH = (animDims >>> 16) & 0xFFFF;
            }
            if (!(res.source() instanceof MarrowPackResources) && !"vanilla".equals(res.sourcePackId())) {
                flags |= HostAssetsCodec.MSPR_FLAG_PACK_OVERRIDE;
            }
            builder.add(id.getNamespace(), path, bytes, flags, frameW, frameH);
        }
    }

    private static int readAnimatedFrameDims(Resource res, byte[] pngBytes) {
        try {
            Optional<AnimationMetadataSection> anim = res.metadata().getSection(AnimationMetadataSection.TYPE);
            return anim.isPresent() ? computeAnimatedFrameDims(anim.get(), pngBytes) : 0;
        } catch (IOException | RuntimeException ex) {
            return 0;
        }
    }

    /**
     * Resolves packed {@code MSPR} frame-0 dimensions ({@link HostAssetsCodec#packFrameDims}) for
     * a PNG with {@link AnimationMetadataSection} metadata. Returns {@code 0} when {@code anim} is
     * null, the PNG header is unreadable, the resolved frame size does not evenly divide the image,
     * or the sprite is already a single frame ({@code fw == imgW && fh == imgH}).
     */
    static int computeAnimatedFrameDims(AnimationMetadataSection anim, byte[] pngBytes) {
        if (anim == null) {
            return 0;
        }
        long dims = HostAssetsCodec.peekPngDimensions(pngBytes);
        if (dims == 0L) {
            return 0;
        }
        int imgW = (int) (dims >>> 32);
        int imgH = (int) dims;
        FrameSize fs = anim.calculateFrameSize(imgW, imgH);
        int fw = fs.width();
        int fh = fs.height();
        if (fw <= 0 || fh <= 0 || fw > imgW || fh > imgH || (imgW % fw) != 0 || (imgH % fh) != 0) {
            return 0;
        }
        if (fw == imgW && fh == imgH) {
            return 0;
        }
        return HostAssetsCodec.packFrameDims(fw, fh);
    }

    private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1024);
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            if (n > maxBytes - total) {
                return null;
            }
            out.write(buf, 0, n);
            total += n;
        }
        return out.toByteArray();
    }
}
