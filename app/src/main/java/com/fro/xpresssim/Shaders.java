package com.fro.xpresssim;

final class Shaders {
    static final String VS =
        "#version 300 es\n" +
        "out vec2 uv;\n" +
        "void main(){\n" +
        "  vec2 p=vec2(float((gl_VertexID<<1)&2),float(gl_VertexID&2));\n" +
        "  uv=p;\n" +
        "  gl_Position=vec4(p*2.0-1.0,0.0,1.0);\n" +
        "}\n";

    static final String CAPTURE_HEAD_OES =
        "#version 300 es\n" +
        "#extension GL_OES_EGL_image_external_essl3 : require\n" +
        "precision highp float;\n" +
        "uniform samplerExternalOES uCam;\n";

    static final String CAPTURE_BODY =
        "uniform mat4 uST;\n" +
        "uniform vec2 uCrop;\n" +
        "uniform vec2 uStep;\n" +
        "in vec2 uv;\n" +
        "out vec4 o;\n" +
        "vec3 tap(vec2 q){\n" +
        "  vec2 s=vec2(q.y,1.0-q.x);\n" +
        "  vec2 t=(uST*vec4(s,0.0,1.0)).xy;\n" +
        "  return texture(uCam,t).rgb;\n" +
        "}\n" +
        "void main(){\n" +
        "  vec2 q=0.5+(uv-0.5)*uCrop;\n" +
        "  vec3 c=tap(q+vec2(-uStep.x,-uStep.y))+tap(q+vec2(uStep.x,-uStep.y))+tap(q+vec2(-uStep.x,uStep.y))+tap(q+vec2(uStep.x,uStep.y));\n" +
        "  o=vec4(c*0.25,1.0);\n" +
        "}\n";

    static final String SENSOR =
        "#version 300 es\n" +
        "precision highp float;\n" +
        "precision highp sampler2DArray;\n" +
        "uniform sampler2DArray uHist;\n" +
        "uniform float uTi[16];\n" +
        "uniform float uReadout;\n" +
        "uniform float uTexp;\n" +
        "uniform float uScale;\n" +
        "uniform float uGain;\n" +
        "uniform float uShot;\n" +
        "uniform float uRead;\n" +
        "uniform float uSeed;\n" +
        "uniform float uVig;\n" +
        "uniform float uBlur;\n" +
        "uniform int uNewest;\n" +
        "uniform vec2 uMv[16];\n" +
        "uniform float uZ[16];\n" +
        "uniform float uZc;\n" +
        "uniform vec2 uHm;\n" +
        "uniform float uDt;\n" +
        "uniform vec3 uQe;\n" +
        "uniform vec3 uCast;\n" +
        "uniform int uMH;\n" +
        "uniform int uLayer;\n" +
        "uniform float uCA;\n" +
        "uniform int uTaps;\n" +
        "uniform vec2 uDisp[64];\n" +
        "uniform float uD0;\n" +
        "uniform float uDdt;\n" +
        "in vec2 uv;\n" +
        "out vec4 o;\n" +
        "vec3 lin(vec3 c){ return mix(c/12.92,pow((c+0.055)/1.055,vec3(2.4)),step(0.04045,c)); }\n" +
        "vec3 samp(int i, vec2 q){\n" +
        "  float l=float(i);\n" +
        "  vec2 h=0.5+(q-0.5)*(uZ[i]/uZc)/uHm;\n" +
        "  vec2 d=vec2(uBlur/352.0,uBlur/288.0)/uHm;\n" +
        "  vec3 a=lin(texture(uHist,vec3(h,l)).rgb)*0.36;\n" +
        "  a+=lin(texture(uHist,vec3(h+vec2(d.x,0.0),l)).rgb)*0.16;\n" +
        "  a+=lin(texture(uHist,vec3(h-vec2(d.x,0.0),l)).rgb)*0.16;\n" +
        "  a+=lin(texture(uHist,vec3(h+vec2(0.0,d.y),l)).rgb)*0.16;\n" +
        "  a+=lin(texture(uHist,vec3(h-vec2(0.0,d.y),l)).rgb)*0.16;\n" +
        "  return a;\n" +
        "}\n" +
        "vec2 dispAt(float t){\n" +
        "  float x=clamp((t-uD0)/uDdt,0.0,62.999);\n" +
        "  int i=int(floor(x)); float f=x-float(i);\n" +
        "  return mix(uDisp[i],uDisp[i+1],f);\n" +
        "}\n" +
        "vec3 at(float t){\n" +
        "  int A=-1; float tA=-1e9;\n" +
        "  for(int i=0;i<16;i++){ float ti=uTi[i]; if(ti>-1e5 && ti<=t && ti>tA){ tA=ti; A=i; } }\n" +
        "  if(A<0){\n" +
        "    int O=uNewest; float tO=1e9;\n" +
        "    for(int i=0;i<16;i++){ float ti=uTi[i]; if(ti>-1e5 && ti<tO){ tO=ti; O=i; } }\n" +
        "    return samp(O,uv);\n" +
        "  }\n" +
        "  int B=A+1; if(B>15) B=0;\n" +
        "  float tB=uTi[B];\n" +
        "  vec2 d;\n" +
        "  if(A!=uNewest && tB>tA){ d=uMv[B]*(uZc/uZ[B])*clamp((t-tA)/(tB-tA),0.0,1.0); }\n" +
        "  else { d=uMv[A]*(uZc/uZ[A])*min((t-tA)/uDt,3.0); }\n" +
        "  return samp(A,uv-d);\n" +
        "}\n" +
        "float hash(vec2 p){ vec3 p3=fract(vec3(p.xyx)*0.1031); p3+=dot(p3,p3.yzx+33.33); return fract((p3.x+p3.y)*p3.z); }\n" +
        "void main(){\n" +
        "  float row=1.0-uv.y;\n" +
        "  float tend=-uReadout*(1.0-row);\n" +
        "  float t0=tend-uTexp;\n" +
        "  vec3 c=vec3(0.0);\n" +
        "  for(int k=0;k<8;k++){\n" +
        "    if(k>=uTaps) break;\n" +
        "    vec2 qq=uv-dispAt(t0+uTexp*(float(k)+0.5)/float(uTaps));\n" +
        "    if(uCA>0.0){ vec2 cc=qq-0.5; c+=vec3(samp(uLayer,0.5+cc*(1.0+uCA)).r,samp(uLayer,qq).g,samp(uLayer,0.5+cc*(1.0-uCA)).b); }\n" +
        "    else c+=samp(uLayer,qq);\n" +
        "  }\n" +
        "  c/=float(uTaps);\n" +
        "  vec2 p=(uv-0.5)*2.0*vec2(11.0/9.0,1.0);\n" +
        "  float r2=dot(p,p)*(81.0/202.0);\n" +
        "  float v=1.0/((1.0+uVig*r2)*(1.0+uVig*r2));\n" +
        "  vec3 rad=c*v*uScale*uQe*uCast;\n" +
        "  ivec2 ip=ivec2(gl_FragCoord.xy);\n" +
        "  int yy=uMH-1-ip.y;\n" +
        "  float m;\n" +
        "  if((yy&1)==0){ m=((ip.x&1)==0)?rad.r:rad.g; } else { m=((ip.x&1)==0)?rad.g:rad.b; }\n" +
        "  vec2 sp=gl_FragCoord.xy+vec2(uSeed*17.13,uSeed*31.71);\n" +
        "  float u1=max(hash(sp),1e-6); float u2=hash(sp+vec2(91.7,13.3));\n" +
        "  float n=sqrt(-2.0*log(u1))*cos(6.2831853*u2);\n" +
        "  float sig=sqrt(max(m,0.0)*uShot*uGain+(uRead*uGain)*(uRead*uGain));\n" +
        "  m=clamp(m+n*sig,0.0,1.0);\n" +
        "  o=vec4(sqrt(m),0.0,0.0,1.0);\n" +
        "}\n";

    static final String SMALL =
        "#version 300 es\n" +
        "precision highp float;\n" +
        "precision highp sampler2DArray;\n" +
        "uniform sampler2DArray uHist;\n" +
        "uniform float uL;\n" +
        "in vec2 uv;\n" +
        "out vec4 o;\n" +
        "void main(){\n" +
        "  vec2 d=1.0/vec2(textureSize(uHist,0).xy);\n" +
        "  vec3 c=texture(uHist,vec3(uv+vec2(-d.x,-d.y),uL)).rgb+texture(uHist,vec3(uv+vec2(d.x,-d.y),uL)).rgb\n" +
        "        +texture(uHist,vec3(uv+vec2(-d.x,d.y),uL)).rgb+texture(uHist,vec3(uv+vec2(d.x,d.y),uL)).rgb;\n" +
        "  o=vec4(c*0.25,1.0);\n" +
        "}\n";

    static final String ISP =
        "#version 300 es\n" +
        "precision highp float;\n" +
        "uniform sampler2D uM;\n" +
        "uniform vec3 uQe;\n" +
        "uniform vec3 uS;\n" +
        "uniform vec3 uBp;\n" +
        "uniform float uK;\n" +
        "out vec4 o;\n" +
        "float sq(float x){ return x*x; }\n" +
        "void main(){\n" +
        "  ivec2 q=ivec2(gl_FragCoord.xy);\n" +
        "  int x=q.x*2; int yt=1+2*q.y;\n" +
        "  float R=sq(texelFetch(uM,ivec2(x,yt),0).r);\n" +
        "  float G1=sq(texelFetch(uM,ivec2(x+1,yt),0).r);\n" +
        "  float G2=sq(texelFetch(uM,ivec2(x,yt-1),0).r);\n" +
        "  float B=sq(texelFetch(uM,ivec2(x+1,yt-1),0).r);\n" +
        "  vec3 c=clamp(vec3(R,(G1+G2)*0.5,B)/uQe,0.0,1.0);\n" +
        "  vec3 e=mix(c*12.92,1.055*pow(max(c,vec3(0.0031308)),vec3(1.0/2.4))-0.055,step(0.0031308,c));\n" +
        "  vec3 d=e-uBp;\n" +
        "  vec3 toe=uS*(d+uK)*(d+uK)/(4.0*uK);\n" +
        "  vec3 y=mix(mix(vec3(0.0),toe,step(-uK,d)),uS*d,step(uK,d));\n" +
        "  o=vec4(clamp(y,0.0,1.0),1.0);\n" +
        "}\n";

    static final String SHARPEN =
        "#version 300 es\n" +
        "precision highp float;\n" +
        "uniform sampler2D uI;\n" +
        "uniform float uAmt;\n" +
        "uniform float uBri;\n" +
        "uniform float uCon;\n" +
        "uniform float uSat;\n" +
        "uniform float uHue;\n" +
        "uniform float uTemp;\n" +
        "out vec4 o;\n" +
        "vec3 f(ivec2 p){ return texelFetch(uI,clamp(p,ivec2(0),textureSize(uI,0)-1),0).rgb; }\n" +
        "void main(){\n" +
        "  ivec2 p=ivec2(gl_FragCoord.xy);\n" +
        "  vec3 c=f(p);\n" +
        "  vec3 b=c*4.0+(f(p+ivec2(1,0))+f(p-ivec2(1,0))+f(p+ivec2(0,1))+f(p-ivec2(0,1)))*2.0\n" +
        "        +f(p+ivec2(1,1))+f(p+ivec2(-1,1))+f(p+ivec2(1,-1))+f(p+ivec2(-1,-1));\n" +
        "  b/=16.0;\n" +
        "  vec3 y=clamp(c+(c-b)*uAmt,0.0,1.0);\n" +
        "  y*=vec3(1.0+0.25*uTemp,1.0,1.0-0.25*uTemp);\n" +
        "  float Yq=dot(y,vec3(0.299,0.587,0.114));\n" +
        "  float I=dot(y,vec3(0.596,-0.274,-0.322));\n" +
        "  float Q=dot(y,vec3(0.211,-0.523,0.312));\n" +
        "  float ch=cos(uHue), sh=sin(uHue);\n" +
        "  float I2=I*ch-Q*sh, Q2=I*sh+Q*ch;\n" +
        "  y=vec3(Yq+0.956*I2+0.621*Q2, Yq-0.272*I2-0.647*Q2, Yq-1.106*I2+1.703*Q2);\n" +
        "  float L=dot(y,vec3(0.299,0.587,0.114));\n" +
        "  y=vec3(L)+(y-vec3(L))*uSat;\n" +
        "  y=(y-0.5)*uCon+0.5+uBri;\n" +
        "  o=vec4(clamp(y,0.0,1.0),1.0);\n" +
        "}\n";

    static final String SHOW =
        "#version 300 es\n" +
        "precision highp float;\n" +
        "uniform sampler2D uT;\n" +
        "in vec2 uv;\n" +
        "out vec4 o;\n" +
        "void main(){ o=texture(uT,uv); }\n";

    private Shaders() {}
}
