package com.persiki84.mediaplayer.render;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.persiki84.mediaplayer.Mediaplayer;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPipelines;

public final class GlassPipelines {
    // BufferBuilder identifies vertex attributes by semantic name starting in 26.2.
    private static VertexFormat.Builder base() {
        return VertexFormat.builder(0)
                .addAttribute("Position", GpuFormat.RGB32_FLOAT)
                .addAttribute("Color", GpuFormat.RGBA8_UNORM)
                .addAttribute("UV0", GpuFormat.RG32_FLOAT)
                .addAttribute("UV1", GpuFormat.RG16_SINT)
                .addAttribute("UV2", GpuFormat.RG16_SINT);
    }

    private static final VertexFormat SHAPE_FORMAT = base().build();
    private static final VertexFormat IMAGE_FORMAT = base()
            .addAttribute("Normal", GpuFormat.RGBA8_SNORM)
            .addAttribute("LineWidth", GpuFormat.R32_FLOAT)
            .build();

    public static final RenderPipeline GLASS = register("glass", SHAPE_FORMAT, true);
    public static final RenderPipeline SHAPE = register("shape", SHAPE_FORMAT, false);
    public static final RenderPipeline IMAGE = register("image", IMAGE_FORMAT, true);
    public static final RenderPipeline SOFT_TEXT = register("soft_text", DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP, true);

    private GlassPipelines() {}

    public static void load() {
        Mediaplayer.LOGGER.debug("Pipelines ready: {}, {}, {}, {}", GLASS, SHAPE, IMAGE, SOFT_TEXT);
    }

    private static RenderPipeline register(String name, VertexFormat format, boolean sampled) {
        RenderPipeline.Builder builder = RenderPipeline.builder()
                .withLocation(Mediaplayer.id("pipeline/" + name))
                .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                .withBindGroupLayout(BindGroupLayouts.MATRICES_PROJECTION)
                .withVertexShader(Mediaplayer.id("core/" + name))
                .withFragmentShader(Mediaplayer.id("core/" + name))
                .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                .withVertexBinding(0, format)
                .withPrimitiveTopology(PrimitiveTopology.QUADS);
        if (sampled) builder.withBindGroupLayout(BindGroupLayouts.SAMPLER0);
        return RenderPipelines.register(builder.build());
    }
}
