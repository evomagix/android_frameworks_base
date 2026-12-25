#extension GL_OES_EGL_image_external : require

precision mediump float;
uniform samplerExternalOES texUnit;
uniform float opacity;
uniform float gamma;
varying vec2 UV;

vec3 mixBvec3(vec3 a, vec3 b, bvec3 sel) {
    return vec3(
        sel.x ? b.x : a.x,
        sel.y ? b.y : a.y,
        sel.z ? b.z : a.z
    );
}

vec3 srgbTransfer(vec3 c) {
    vec3 g = 1.055 * pow(max(c, vec3(0.0)), vec3(1.0 / 2.4)) - 0.055;
    vec3 lin = 12.92 * c;
    return mixBvec3(g, lin, lessThan(c, vec3(0.0031308)));
}

vec3 srgbTransferInv(vec3 c) {
    vec3 g = pow((c + 0.055) / 1.055, vec3(2.4));
    vec3 lin = c / 12.92;
    return mixBvec3(g, lin, lessThan(c, vec3(0.04045)));
}

void main()
{
    vec4 color = texture2D(texUnit, UV);
    if (gamma < 0.0) {
        vec3 inRgb = srgbTransferInv(color.rgb);
        vec3 fade = inRgb * opacity * opacity;
        gl_FragColor = vec4(srgbTransfer(fade), 1.0);
    } else {
        vec3 rgb = pow(color.rgb * opacity, vec3(gamma));
        gl_FragColor = vec4(rgb, 1.0);
    }
}
