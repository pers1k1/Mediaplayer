package com.persiki84.mediaplayer.island;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;

import java.util.HashMap;
import java.util.Map;

public final class CoverTexture {
    private static final int USAGE = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING;
    // ExternalTextureProvider only borrows its texture, including across resource reloads.
    private static final Map<Identifier, TextureResources> slots = new HashMap<>();
    private final TextureResources resources;
    private final int edge;

    public CoverTexture(NativeImage[] levels) {
        RenderSystem.assertOnRenderThread();
        edge = levels[0].getWidth();
        var device = RenderSystem.getDevice();
        var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR, true);
        var texture = device.createTexture("Mediaplayer cover", USAGE, GpuFormat.RGBA8_UNORM, edge, edge, 1, levels.length);
        try {
            var encoder = device.createCommandEncoder();
            for (int level = 0; level < levels.length; level++) {
                levels[level].writeToGpuTexture(encoder, texture, level, 0, 0, 0);
            }
            resources = new TextureResources(texture, device.createTextureView(texture), sampler);
        } catch (RuntimeException | Error failure) {
            texture.close();
            throw failure;
        }
    }

    void register(Identifier id) {
        try {
            Minecraft.getInstance().getTextureManager().registerProvider(id, new ExternalTextureProvider(resources));
        } catch (RuntimeException | Error failure) {
            resources.close();
            throw failure;
        }
        TextureResources previous = slots.put(id, resources);
        if (previous != null) previous.close();
    }

    public static void releaseAll() {
        var manager = Minecraft.getInstance().getTextureManager();
        slots.forEach((id, resources) -> {
            manager.release(id);
            resources.close();
        });
        slots.clear();
    }

    public int edge() {
        return edge;
    }

    public static void discard(NativeImage[] levels) {
        if (levels == null) return;
        for (NativeImage level : levels) if (level != null) level.close();
    }
}
