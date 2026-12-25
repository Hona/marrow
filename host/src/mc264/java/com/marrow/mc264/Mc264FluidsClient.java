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
        double surfaceY = bp.getY() + fs.getHeight(mc.level, bp);
        if (pos.y > surfaceY) {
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