package com.persiki84.mediaplayer.mixin;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GlyphSource;
import net.minecraft.network.chat.FontDescription;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Font.class)
public interface FontAccess {
    @Invoker("getGlyphSource")
    GlyphSource mediaplayer$source(FontDescription face);
}
