#version 150

// OpenGL bindings supplied by Minecraft. The preview host generates the fragment entry point.
uniform sampler2D Sampler0;
uniform sampler2D PreviewScene;
uniform sampler2D PreviewDepth;
uniform int PreviewNode;
uniform float PreviewTime;
uniform float PreviewFlat;
uniform vec2 PreviewSize;
uniform float PreviewPremultiplied;
#define LogicalSize PreviewSize
#define SourceSize PreviewSize

in vec2 texCoord;
in vec3 relativePosition;
in vec3 worldNormal;
in vec3 objectPosition;
out vec4 fragColor;
