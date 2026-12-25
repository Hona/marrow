package com.marrow.mc264;

import com.marrow.hostcore.McntDefs;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.entity.NoopRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.resources.Identifier;

/**
 * Client-only {@link MobRenderer} for {@link MarrowEntity} types carrying
 * {@link McntDefs#ENT_MOB_RENDERER}.
 *
 * <p>Returns {@code null} from {@link #getRenderType} so the empty base model emits no draw calls
 * or missing-texture warnings, while running the full {@code LivingEntityRenderer} pipeline:
 * ground shadow, body/death rotations, nametag, {@code Ui.entity} preview, and
 * {@link Mc264Wearables#onSubmitLivingAttachments} (including hurt red overlay via
 * {@code ATTACH_FLAG_HURT_OVERLAY}).
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264MobRenderer
    extends MobRenderer<MarrowEntity, LivingEntityRenderState, Mc264MobRenderer.EmptyModel> {

    private static final Identifier UNUSED_TEXTURE =
        Identifier.withDefaultNamespace("textures/misc/unknown_pack.png");
    private static final float MAX_SHADOW_RADIUS = 4.0f;

    /** Zero-cube {@link EntityModel} backing {@link Mc264MobRenderer}. */
    public static final class EmptyModel extends EntityModel<LivingEntityRenderState> {
        public EmptyModel() {
            super(new ModelPart(List.of(), Map.of()));
        }
    }

    /** Distinct per-entity-type provider so {@code MappedRegistry.register} never sees duplicate values. */
    static final class Provider implements EntityRendererProvider<MarrowEntity> {
        private final float shadowRadius;

        Provider(float shadowRadius) {
            this.shadowRadius = shadowRadius;
        }

        float shadowRadius() {
            return shadowRadius;
        }

        @Override
        public EntityRenderer<MarrowEntity, ?> create(EntityRendererProvider.Context ctx) {
            return new Mc264MobRenderer(ctx, shadowRadius);
        }
    }

    public Mc264MobRenderer(EntityRendererProvider.Context ctx, float shadowRadius) {
        super(ctx, new EmptyModel(), shadowRadius);
    }

    /** Computes the shadow radius for {@code ed} ({@code 0.0f} when {@link McntDefs#ENT_NO_SHADOW} is set). */
    static float shadowRadiusFor(McntDefs.EntityDef ed) {
        if (ed == null || (ed.flags & McntDefs.ENT_NO_SHADOW) != 0) {
            return 0.0f;
        }
        float w = Float.isFinite(ed.width) && ed.width > 0.0f ? ed.width : 0.6f;
        return Math.clamp(w * 0.5f, 0.0f, MAX_SHADOW_RADIUS);
    }

    private static final class NoopProvider implements EntityRendererProvider<MarrowEntity> {
        @Override
        public EntityRenderer<MarrowEntity, ?> create(EntityRendererProvider.Context ctx) {
            return new NoopRenderer<>(ctx);
        }
    }

    /** Allocates a fresh {@link EntityRendererProvider} instance for one {@link MarrowEntity} type. */
    static EntityRendererProvider<MarrowEntity> newProvider(McntDefs.EntityDef ed) {
        return new Provider(shadowRadiusFor(ed));
    }

    /**
     * Registers a distinct {@link Mc264MobRenderer} (when {@link McntDefs#ENT_MOB_RENDERER} is set)
     * or {@link NoopRenderer} provider for {@code key}. Kept here so {@code Mc264Adapter} stays
     * free of client-only return types on dedicated servers.
     */
    static void registerProvider(
        WritableRegistry<EntityRendererProvider<?>> registry,
        Identifier key,
        McntDefs.EntityDef ed
    ) {
        if (registry == null || key == null || registry.containsKey(key)) {
            return;
        }
        EntityRendererProvider<MarrowEntity> prov = (ed != null && (ed.flags & McntDefs.ENT_MOB_RENDERER) != 0)
            ? newProvider(ed)
            : new NoopProvider();
        Registry.register(registry, key, prov);
    }

    @Override
    public LivingEntityRenderState createRenderState() {
        return new LivingEntityRenderState();
    }

    @Override
    public Identifier getTextureLocation(LivingEntityRenderState state) {
        return UNUSED_TEXTURE;
    }

    @Override
    protected RenderType getRenderType(
        LivingEntityRenderState state,
        boolean bodyVisible,
        boolean translucentToPlayer,
        boolean glowing
    ) {
        return null;
    }
}
