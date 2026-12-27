package com.persiki84.mediaplayer.mixin;

import com.persiki84.mediaplayer.render.SoftGlyphs;
import net.minecraft.client.gui.font.FontTexture;
import net.minecraft.client.gui.font.GlyphRenderTypes;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FontTexture.class)
public abstract class FontTextureMixin {
    @Shadow @Final private TextureResources texture;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void mediaplayer$softenModAtlas(TextureManager manager, Identifier id, GlyphRenderTypes types,
                                            boolean colored, CallbackInfo callback) {
        if (!colored && SoftGlyphs.claims(id.toString())) SoftGlyphs.remember(texture.textureView());
    }
}
