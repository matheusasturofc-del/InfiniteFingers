#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
// Câmera -> textura comum, já com rotação/espelho e recorte central.
in highp vec2 vUv;
out vec4 o;
uniform samplerExternalOES uOes;
uniform highp mat4 uTexMat;
uniform highp vec2 uCrop;
void main() {
    highp vec2 uv = (vUv - 0.5) * uCrop + 0.5;
    o = vec4(texture(uOes, (uTexMat * vec4(uv, 0.0, 1.0)).xy).rgb, 1.0);
}
