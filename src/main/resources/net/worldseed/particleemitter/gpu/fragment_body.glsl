#if defined(AFFECTED_BY_FOG_AND_LIGHT) && !defined(IS_GRAYSCALE)
#define GPU_PARTICLES
layout(location = 4) flat in ivec4 fxA;
layout(location = 5) flat in ivec4 fxB;
layout(location = 6) in vec3 fxP;
layout(location = 7) flat in vec4 fxC;
float fxH(vec2 p){p=fract(p*vec2(.12334,.45621)+.17);p+=dot(p,p.yx+31.32);return fract((p.x+p.y)*p.x*97.3);}
float fxEdge(float a,float R,float t){return R*(1.+.07*sin(3.*a+t*1.3)+.05*sin(5.*a-t*2.1+1.)+.035*sin(9.*a+t*.9));}
vec3 fxPal(int i){return texelFetch(Sampler0,fxA.xy+ivec2(i,1),0).rgb;}
vec4 fxColor(){
    float t=fxP.z;
    if(fxA.z==0){
        int z=fxB.z;vec4 s=texelFetch(Sampler0,fxB.xy+clamp(ivec2(floor(fxP.xy*float(z))),ivec2(0),ivec2(z-1)),0);
        if(s.a<.5)return vec4(0);
        return vec4(fxPal(clamp(int(s.r*255.+.5)+fxA.w,0,7)),1);
    }
    if(fxA.z==1){
        vec2 c=vec2(floor(fxP.x*26.),floor(fxP.y*fxC.x));float a=(c.x+.5)/26.,v=(c.y+.5)/fxC.x,n=fxH(c);
        if(v<.3+a*.66+(n-.5)*.14||v>1.-fxH(vec2(c.x,9.))*.09-a*.06)return vec4(0);
        float k=a*1.05+(1.-v)*.55;if(n<(k-.55)*1.3)return vec4(0);
        float l=k*3.6+(n-.5)*.7;return vec4(fxPal(l<.7?0:l<1.5?1:l<2.4?2:l<3.3?3:4),mix(.95,.4,a));
    }
    if(fxA.z==2){
        vec2 c=floor(fxP.xy)+.5;float r=length(c),e=1.-pow(1.-t,2.4),R=fxC.x,w=mix(R*.34+1.5,1.2,t),d=R*e-r,n=fxH(c+.5);
        if(d<0.||d>w)return vec4(0);float k=d/w;if(n<t*1.25-.3+k*.45)return vec4(0);
        float l=k*3.+t*2.+n*.8;return vec4(fxPal(l<.9?0:l<1.9?1:l<2.9?2:l<3.9?3:4),.95-.35*t);
    }
    float R=fxC.w;
    if(fxA.w==1){ // the light over the rim
        float c=floor(fxP.x*R*.62),y=floor(fxP.y),q=floor(t*5.),f=fract(t*5.),b=mix(fxH(vec2(c,q)),fxH(vec2(c,q+1.)),f);
        float v=1.-y/(R*1.5*(.12+.88*b*b));if(v<=0.)return vec4(0);
        float l=floor(v*v*4.+fxH(vec2(c,floor(y*.34-t*9.)))*1.4)/5.;if(l<=0.)return vec4(0);
        return vec4(mix(fxPal(13),fxPal(14),l),l*.5);
    }
    vec2 c=floor(fxP.xy)+.5;float r=length(c),a=atan(c.y,c.x),d=r-fxEdge(a,R,t);
    if(d<0.){ // down the well: where the line of sight meets its wall
        vec3 ray=normalize(vec3(fxP.x,0,fxP.y)-fxC.xyz);float A=dot(ray.xz,ray.xz),B=dot(fxP.xy,ray.xz),C=min(0.,dot(fxP.xy,fxP.xy)-R*R);
        float s=A<1e-5?1e4:(-B+sqrt(max(0.,B*B-A*C)))/A,deep=floor(-ray.y*s);if(deep>39.)return vec4(.008,.012,.03,1);
        vec2 h=fxP.xy+ray.xz*s;float n=floor(atan(h.y,h.x)*R*.95),u=fxH(vec2(n,3.)),f=fxH(vec2(n,floor(deep*.5-t*(9.+u*8.))));
        float l=deep*.34+f*1.5+u*.9;return vec4(fxPal(l<1.1?0:l<1.9?1:l<2.8?2:l<3.8?3:l<5.2?4:5),1);
    }
    float n=fxH(c+floor(t*10.)*7.),m=fxH(c),s=.5+.5*sin(a*4.-d*.5+t*6.5),v=1.-d/min(R*.5,2.2+5.2*s*s);
    if(v>0.){float l=v*3.2+(n-.5)*1.3+s*.8;return vec4(fxPal(l>3.1?6:l>2.2?7:l>1.3?8:l>.6?9:10),1);}
    float o=1.-d/(4.+R*.45);if(m>o*1.15)return vec4(0);return vec4(fxPal(m<o*.5?11:12),.9);
}
#endif
