package com.marrow.mc264;

import com.marrow.hostcore.McntDefs;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.NoopRenderer;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.resources.model.sprite.MaterialBaker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector4f;

/**
 * Client-only {@link FluidModel} baking, submerged fluid fog, and {@link MarrowPlainEntity}
 * {@link NoopRenderer} registration for Minecraft {@code 26.4.1}.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264FluidsClient {
    private Mc264FluidsClient() {}

    /**
     * {@code tailFilterReturn} hook on {@code FluidStateModelSet.bake(MaterialBaker)}.
     * Bakes and inserts a {@link FluidModel} for every registered {@link Mc264Fluids.MarrowFlowingFluid}.
     */
    public static Map<Fluid, FluidModel> onBakeFluidModels(Map<Fluid, FluidModel> orig, MaterialBaker baker) {
        List<Mc264Fluids.MarrowFlowingFluid> fluids = Mc264Fluids.registeredFluids();
        if (fluids.isEmpty() || baker == null) {
            Mc264FluidBoxModel.onFluidModelsBaked(orig);
            return orig;
        }
        Map<Fluid, FluidModel> out = new HashMap<>(orig != null ? orig : Map.of());
        for (Mc264Fluids.MarrowFlowingFluid f : fluids) {
            Identifier fid = f.id();
            McntDefs.FluidExtras ex = f.extras();
            boolean forceTrans = ex.hasFlag(McntDefs.MFLX_TRANSLUCENT);
            Identifier stillId = parseOrDefault(ex.stillTex(), fid.getNamespace(), "block/" + fid.getPath() + "_still");
            Identifier flowId = parseOrDefault(ex.flowTex(), fid.getNamespace(), "block/" + fid.getPath() + "_flowing");
            Identifier ovId = ex.overlayTex().isEmpty() ? null : Identifier.tryParse(ex.overlayTex());
            Material stillMat = new Material(stillId, forceTrans);
            Material flowMat = new Material(flowId, forceTrans);
            Material ovMat = ovId != null ? new Material(ovId, forceTrans) : null;
            BlockTintSource tint = null;
            int rgba = f.def().colorRgba();
            if (!ex.hasFlag(McntDefs.MFLX_NO_TINT) && rgba != 0 && rgba != 0xFFFF_FFFF) {
                int argb = ((rgba & 0xFF) << 24) | (rgba >>> 8);
                tint = state -> argb;
            }
            FluidModel.Unbaked unbaked = new FluidModel.Unbaked(stillMat, flowMat, ovMat, tint);
            String dbg = "marrow:fluid/" + fid;
            out.put(f, unbaked.bake(baker, () -> dbg));
        }
        Mc264FluidBoxModel.onFluidModelsBaked(out);
        return out;
    }

    private static Identifier parseOrDefault(String raw, String ns, String defaultPath) {
        if (raw != null && !raw.isEmpty()) {
            Identifier p = Identifier.tryParse(raw);
            if (p != null) return p;
        }
        return Identifier.fromNamespaceAndPath(ns, defaultPath);
    }

    /** Applies {@code MFLX} submerged fog when the active camera is inside a {@link Mc264Fluids.MarrowFlowingFluid}. */
    static void applyFluidFog(Minecraft mc, FogData fogData) {
        if (!Mc264Fluids.hasFogFluids() || mc == null || mc.level == null || mc.gameRenderer == null || fogData == null) {
            return;
        }
        Camera cam = mc.gameRenderer.mainCamera();
        if (cam == null) return;
        Vec3 pos = cam.position();
        BlockPos bp = cam.blockPosition();
        FluidState fs = mc.level.getFluidState(bp);
        if (fs.isEmpty() || !(fs.getType() instanceof Mc264Fluids.MarrowFlowingFluid mff)) {
            return;
        }
        float fh = fs.getHeight(mc.level, bp);
        if (mff.isInverted()) {
            if (pos.y < bp.getY() + 1.0 - fh) return;
        } else if (pos.y > bp.getY() + fh) {
            return;
        }
        McntDefs.FluidExtras ex = mff.extras();
        int rgba = ex.fogRgba();
        if ((rgba & 0xFF) == 0) return;
        float r = ((rgba >>> 24) & 0xFF) / 255.0f;
        float g = ((rgba >>> 16) & 0xFF) / 255.0f;
        float b = ((rgba >>> 8) & 0xFF) / 255.0f;
        float a = (rgba & 0xFF) / 255.0f;
        if (fogData.color != null) {
            fogData.color.set(r, g, b, a);
        } else {
            fogData.color = new Vector4f(r, g, b, a);
        }
        boolean spectator = mc.player != null && mc.player.isSpectator();
        float start = spectator ? -8.0f : ex.fogStart();
        float end = spectator ? Math.max(ex.fogEnd(), fogData.renderDistanceEnd * 0.5f) : ex.fogEnd();
        fogData.environmentalStart = start;
        fogData.environmentalEnd = end;
        fogData.renderDistanceStart = start;
        fogData.renderDistanceEnd = end;
        fogData.skyEnd = end;
        fogData.cloudEnd = end;
    }

    /**
     * Distinct {@link NoopRenderer} provider class. {@code MappedRegistry.register} enforces
     * value-identity uniqueness, so a shared non-capturing {@code NoopRenderer::new} reference
     * throws {@code IllegalStateException} when 2 or more {@code ENT_NON_LIVING} entities exist.
     */
    private static final class PlainNoopRendererProvider implements EntityRendererProvider<MarrowPlainEntity> {
        @Override
        public EntityRenderer<MarrowPlainEntity, ?> create(EntityRendererProvider.Context ctx) {
            return new NoopRenderer<>(ctx);
        }
    }

    /**
     * Redirect hook on {@code FluidRenderer.tesselate} inside {@code SectionCompiler.compile}.
     * Mirrors the neighbor lookup and emitted {@code BakedQuad} vertices vertically around the
     * block ({@code y -> 1.0f - y}, reversed winding, swapped {@code UP}/{@code DOWN}) for
     * {@link McntDefs#MFLX_INVERTED_FLOW} fluids so ceiling pools and rising columns render cleanly.
     */
    public static void onTesselateFluid(
        net.minecraft.client.renderer.block.FluidRenderer renderer,
        net.minecraft.client.renderer.block.BlockAndTintGetter getter,
        BlockPos pos,
        net.minecraft.client.renderer.block.FluidRenderer.Output out,
        net.minecraft.world.level.block.state.BlockState blockState,
        FluidState fluidState
    ) {
        if (!Mc264Fluids.hasInvertedFluids()
            || fluidState == null
            || !(fluidState.getType() instanceof Mc264Fluids.MarrowFlowingFluid mff)
            || !mff.isInverted()) {
            renderer.tesselate(getter, pos, out, blockState, fluidState);
            return;
        }
        YFlippedGetter flippedGetter = new YFlippedGetter(getter, pos.getY());
        net.minecraft.client.renderer.block.FluidRenderer.Output flippedOut =
            (layer, ox, oy, oz, quad, a, b, c) -> out.put(layer, ox, oy, oz, flipFluidQuadY(quad), a, b, c);
        renderer.tesselate(flippedGetter, pos, flippedOut, blockState, fluidState);
    }

    /** Mirrors a unit-block fluid {@code BakedQuad} across {@code y = 0.5} and reverses winding. */
    static net.minecraft.client.resources.model.geometry.BakedQuad flipFluidQuadY(
        net.minecraft.client.resources.model.geometry.BakedQuad q
    ) {
        org.joml.Vector3f p0 = flipY(q.position0());
        org.joml.Vector3f p1 = flipY(q.position1());
        org.joml.Vector3f p2 = flipY(q.position2());
        org.joml.Vector3f p3 = flipY(q.position3());
        net.minecraft.core.Direction d = q.direction();
        if (d == net.minecraft.core.Direction.UP) d = net.minecraft.core.Direction.DOWN;
        else if (d == net.minecraft.core.Direction.DOWN) d = net.minecraft.core.Direction.UP;
        return new net.minecraft.client.resources.model.geometry.BakedQuad(
            p0, p3, p2, p1,
            q.packedUV0(), q.packedUV3(), q.packedUV2(), q.packedUV1(),
            d, q.materialInfo()
        );
    }

    private static org.joml.Vector3f flipY(org.joml.Vector3fc v) {
        return new org.joml.Vector3f(v.x(), 1.0f - v.y(), v.z());
    }

    private static final class YFlippedGetter implements net.minecraft.client.renderer.block.BlockAndTintGetter {
        private final net.minecraft.client.renderer.block.BlockAndTintGetter delegate;
        private final int twoPivotY;
        private final BlockPos.MutableBlockPos scratch = new BlockPos.MutableBlockPos();

        YFlippedGetter(net.minecraft.client.renderer.block.BlockAndTintGetter delegate, int pivotY) {
            this.delegate = delegate;
            this.twoPivotY = pivotY * 2;
        }

        private BlockPos flip(BlockPos p) {
            return scratch.set(p.getX(), twoPivotY - p.getY(), p.getZ());
        }

        @Override public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos p) {
            return delegate.getBlockEntity(flip(p));
        }
        @Override public net.minecraft.world.level.block.state.BlockState getBlockState(BlockPos p) {
            return delegate.getBlockState(flip(p));
        }
        @Override public FluidState getFluidState(BlockPos p) {
            return delegate.getFluidState(flip(p));
        }
        @Override public net.minecraft.world.level.lighting.LevelLightEngine getLightEngine() {
            return delegate.getLightEngine();
        }
        @Override public int getBrightness(net.minecraft.world.level.LightLayer layer, BlockPos p) {
            return delegate.getBrightness(layer, flip(p));
        }
        @Override public int getRawBrightness(BlockPos p, int skyDarken) {
            return delegate.getRawBrightness(flip(p), skyDarken);
        }
        @Override public boolean canSeeSky(BlockPos p) {
            return delegate.canSeeSky(flip(p));
        }
        @Override public net.minecraft.world.level.CardinalLighting cardinalLighting() {
            return delegate.cardinalLighting();
        }
        @Override public int getBlockTint(BlockPos p, net.minecraft.world.level.ColorResolver resolver) {
            return delegate.getBlockTint(flip(p), resolver);
        }
        @Override public int getHeight() { return delegate.getHeight(); }
        @Override public int getMinY() { return delegate.getMinY(); }
    }

    /** Allocates a fresh {@link NoopRenderer} provider instance for one {@link MarrowPlainEntity} type. */
    static EntityRendererProvider<MarrowPlainEntity> newPlainNoopRendererProvider() {
        return new PlainNoopRendererProvider();
    }

    /** Registers a distinct {@link NoopRenderer} provider for every registered {@link MarrowPlainEntity} type. */
    static void registerPlainEntityRenderers(WritableRegistry<EntityRendererProvider<?>> registry) {
        if (registry == null || !Mc264BlockExtras.hasPlainEntities()) {
            return;
        }
        for (EntityType<MarrowPlainEntity> type : MarrowPlainEntity.registeredTypes()) {
            Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
            if (key != null && !registry.containsKey(key)) {
                Registry.register(registry, key, newPlainNoopRendererProvider());
            }
        }
    }
}