#version 150

in vec2 localPos;
in vec4 vertexColor;

uniform vec4 ColorModulator;
uniform vec2 RectHalfSize;
uniform float Radius;
uniform float BorderWidth;
uniform vec4 BorderColor;
uniform float GlowSpread;
uniform vec4 GlowColor;
uniform float TopHighlightAlpha;

out vec4 fragColor;

float sdRoundedBox(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + vec2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
}

void main() {
    float maxRadius = min(RectHalfSize.x, RectHalfSize.y);
    float r = clamp(Radius, 0.0, maxRadius);
    float dist = sdRoundedBox(localPos, RectHalfSize, r);
    float aa = max(fwidth(dist), 0.35) * 0.75;

    float outerAlpha = 1.0 - smoothstep(-aa, aa, dist);

    vec4 fillCol = vertexColor;
    if (TopHighlightAlpha > 0.001 && localPos.y < -RectHalfSize.y + 3.0 && dist <= 0.0) {
        float topBand = (1.0 - smoothstep(-RectHalfSize.y, -RectHalfSize.y + 1.5, localPos.y))
            * smoothstep(-2.0, -0.15, dist);
        fillCol.rgb = mix(fillCol.rgb, vec3(1.0), clamp(topBand * TopHighlightAlpha, 0.0, 1.0));
    }

    vec4 baseResult = vec4(fillCol.rgb, fillCol.a * outerAlpha);

    if (BorderWidth > 0.001 && BorderColor.a > 0.001) {
        float innerMask = smoothstep(-BorderWidth - aa, -BorderWidth + aa, dist);
        float borderCov = outerAlpha * innerMask;
        float bAlpha = borderCov * BorderColor.a;
        float outA = bAlpha + baseResult.a * (1.0 - bAlpha);
        vec3 outRgb = outA > 0.0001
            ? (BorderColor.rgb * bAlpha + baseResult.rgb * baseResult.a * (1.0 - bAlpha)) / outA
            : vec3(0.0);
        baseResult = vec4(outRgb, outA);
    }

    if (GlowSpread > 0.001 && GlowColor.a > 0.001) {
        float glowAlpha = (1.0 - smoothstep(0.0, GlowSpread, max(dist, 0.0))) * (1.0 - outerAlpha) * GlowColor.a;
        float outA = baseResult.a + glowAlpha * (1.0 - baseResult.a);
        vec3 outRgb = outA > 0.0001
            ? (baseResult.rgb * baseResult.a + GlowColor.rgb * glowAlpha * (1.0 - baseResult.a)) / outA
            : vec3(0.0);
        baseResult = vec4(outRgb, outA);
    }

    vec4 finalColor = baseResult * ColorModulator;
    if (finalColor.a < 0.002) {
        discard;
    }
    fragColor = finalColor;
}
