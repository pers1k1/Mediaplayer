package com.persiki84.mediaplayer.render;

import com.persiki84.mediaplayer.Mediaplayer;
import com.persiki84.mediaplayer.config.IslandFlag;
import com.persiki84.mediaplayer.config.IslandSettings;
import com.persiki84.mediaplayer.mixin.FontAccess;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GlyphSource;
import net.minecraft.client.gui.font.glyphs.SpecialGlyphs;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.MutableComponent;

import java.util.IdentityHashMap;
import java.util.Map;

// WHY: шрифт тот же, что в BattleCraft (Inter, size 8.5), и хранится копиями с передискретизацией
// WHY: от 1 до 6 с шагом 0.25. Атлас читается со сглаживанием (SoftGlyphs), и берётся ближайшая
// WHY: копия не меньше плотности строки: растр только уменьшается, а уменьшение со сглаживанием
// WHY: даёт мягкие буквы без зерна на любом дробном размере
public final class Typeface {
    private static final float FINEST = 1.0f;
    private static final float STEP = 0.25f;
    private static final int STEPS = 21;
    private static final int CACHE_LIMIT = 512;
    private static final Map<GlyphSource, Map<Component, Component>> styled = new IdentityHashMap<>();
    private static GlyphSource vanilla;
    private static final FontDescription[][] faces = new FontDescription[Weight.values().length][STEPS];

    static {
        for (Weight weight : Weight.values()) {
            for (int index = 0; index < STEPS; index++) {
                int hundredths = Math.round((FINEST + STEP * index) * 100.0f);
                faces[weight.ordinal()][index] = new FontDescription.Resource(
                        Mediaplayer.id(weight.face() + "_" + hundredths));
            }
        }
    }

    private Typeface() {}

    public static boolean modded() {
        return IslandSettings.on(IslandFlag.MOD_FONT);
    }

    public static Component styled(Font font, Component text, Weight weight, float pixelsPerUnit) {
        if (!modded()) return text;

        FontDescription face = face(weight, pixelsPerUnit);
        GlyphSource source = source(font, face);
        Map<Component, Component> cache = styled.computeIfAbsent(source, unused -> new IdentityHashMap<>());
        if (cache.size() > CACHE_LIMIT) cache.clear();
        Component cached = cache.get(text);
        if (cached != null) return cached;
        Component result = withFallback(text, face, source);
        cache.put(text, result);
        return result;
    }

    // Test the active resource pack. Referencing the default font in all 42 JSON
    // files would make Minecraft index the full Unicode provider 42 times.
    private static Component withFallback(Component text, FontDescription face, GlyphSource source) {
        String value = text.getString();
        MutableComponent mixed = null;
        int start = 0;
        for (int i = 0; i < value.length();) {
            int point = value.codePointAt(i);
            int next = i + Character.charCount(point);
            if (source.getGlyph(point).info() == SpecialGlyphs.MISSING) {
                if (next == value.length() && i == 0) return text;
                if (mixed == null) mixed = Component.empty().setStyle(text.getStyle());
                if (start < i) mixed.append(Component.literal(value.substring(start, i)).withStyle(s -> s.withFont(face)));
                mixed.append(value.substring(i, next));
                start = next;
            }
            i = next;
        }
        if (mixed == null) return text.copy().withStyle(style -> style.withFont(face));
        if (start < value.length()) mixed.append(Component.literal(value.substring(start)).withStyle(s -> s.withFont(face)));
        return mixed;
    }

    private static GlyphSource source(Font font, FontDescription face) {
        FontAccess access = (FontAccess) font;
        GlyphSource current = access.mediaplayer$source(FontDescription.DEFAULT);
        if (current != vanilla) {
            styled.clear();
            vanilla = current;
        }
        return face == FontDescription.DEFAULT ? current : access.mediaplayer$source(face);
    }

    // WHY: ванильный шрифт пиксельный и читается без сглаживания, поэтому его кегль подгоняется к
    // WHY: целому числу пикселей вверх; шрифт мода читается со сглаживанием и кегль не трогает
    public static float fit(float scale, float basePixels) {
        float density = scale * basePixels;
        if (modded() || basePixels <= 0.0f || density <= 0.0f) return scale;

        return Math.max(1.0f, (float) Math.ceil(density - 0.05f)) / basePixels;
    }

    // WHY: игра округляет ширину буквы до пикселя растра той копии, которой строка рисуется, поэтому
    // WHY: мерить строку можно только той же копией: копия 1.0 давала другую ширину, и на длинном
    // WHY: названии бегущая строка и раскладка острова съезжали на несколько единиц
    public static Object faceKey(Font font, Weight weight, float pixelsPerUnit) {
        return source(font, modded() ? face(weight, pixelsPerUnit) : FontDescription.DEFAULT);
    }

    private static FontDescription face(Weight weight, float pixelsPerUnit) {
        int index = (int) Math.ceil((pixelsPerUnit - FINEST) / STEP - 0.01f);
        return faces[weight.ordinal()][Math.max(0, Math.min(STEPS - 1, index))];
    }
}
