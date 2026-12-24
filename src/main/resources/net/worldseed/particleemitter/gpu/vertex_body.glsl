#ifdef GPU_PARTICLES
layout(location = 4) flat out ivec4 fxA; // glyph origin, mode (-1: ordinary text), palette step
layout(location = 5) flat out ivec4 fxB; // sprite origin and size
layout(location = 6) out vec3 fxP;       // place on the quad, age
layout(location = 7) flat out vec4 fxC;  // mode's own
uint fxSeed;
float fxRand(){fxSeed=fxSeed*747796405u+2891336453u;uint w=((fxSeed>>((fxSeed>>28u)+4u))^fxSeed)*277803737u;return float(((w>>22u)^w)>>8u)/16777216.0;}
ivec3 fxT(ivec2 p){return ivec3(texelFetch(Sampler0,p,0).rgb*255.0+0.5);}
float fxEdge(float a,float R,float t){return R*(1.+.07*sin(3.*a+t*1.3)+.05*sin(5.*a-t*2.1+1.)+.035*sin(9.*a+t*.9));}
vec3 fxPath(ivec2 o,int i,int b){ivec3 p=fxT(o+ivec2(i*4+b*2,2)),q=fxT(o+ivec2(i*4+b*2+1,2));return vec3(p*256+q)/64.0-512.0;}
float fxLong(int code){return code==0?1.0:exp2(float(code-64)*4.0/63.0);} // length over width
bool fxDraw(){
    if(textureSize(Sampler0,0)!=ivec2(256))return false;
    vec2 uv=UV0*256.0;ivec2 hi=ivec2(greaterThan(fract(uv),vec2(0.5))),at=ivec2(floor(uv));
    ivec4 m=ivec4(texelFetch(Sampler0,at,0)*255.0+0.5);
    if(m.b!=167||m.a!=253)return false;
    ivec2 o=at-hi*(m.rg-1);
    fxP=vec3(0);fxC=vec4(0);fxB=ivec4(0);
    ivec3 k1=fxT(o+ivec2(1,0));fxA=ivec4(o,k1.r,0);
    gl_Position=vec4(2,2,2,1);
    int op=int(Color.a*255.0+0.5);
    if(op<=128)return true;
    float part=fract(GameTime*24000.0),guess=(float(op)-127.5)/127.0*float(k1.b);
    float age=(round(guess-part)+part+1.0)*0.05;
    ivec3 rgb=ivec3(Color.rgb*255.0+0.5);int bits=rgb.r<<16|rgb.g<<8|rgb.b,extra=(UV2.x>>4&15)|(UV2.y>>4&15)<<4;
    float unit=0.25*exp2(k1.r==0?float(extra&31)*4.0/31.0:float(extra)*4.0/255.0)/16.0;
    ivec3 k2=fxT(o+ivec2(2,0)),k3=fxT(o+ivec2(3,0)),k4=fxT(o+ivec2(4,0)),k5=fxT(o+ivec2(5,0)),k6=fxT(o+ivec2(6,0)),k7=fxT(o+ivec2(7,0));
    if(k1.r==1){ // the ribbon a blade leaves
        age+=.03; // the blade is drawn a little ahead of the clip's own time
        float yaw=float(bits&4095)*6.2831853/4096.0,c=cos(yaw),s=sin(yaw),dur=float(k7.g)/100.0,W=0.14,far=fxLong(bits>>17&127);
        int seg=bits>>12&31,n=k7.r;
        if(age>=dur+W*.75)return true;
        float top=min(age,dur),low=max(0.0,age-W);if(top-low<.003)return true;
        vec3 q[4];float us[2];
        for(int i=0;i<2;i++){
            float b=mix(top,low,float(seg+i)/28.0),f=clamp(b/dur*float(n-1),0.0,float(n)-1.0001);int j=int(f);us[i]=max(0.0,(age-b)/W);
            for(int e=0;e<2;e++){vec3 p=mix(fxPath(o,j,e),fxPath(o,j+1,e),f-float(j));p.xz*=vec2(-1.0,-far);q[i*2+e]=Position+vec3(p.x*c-p.z*s,p.y,p.x*s+p.z*c)*unit;}
        }
        // The text pipeline draws front faces only: turn the quad to the eye.
        bool turn=dot(cross(q[1]-q[0]+q[3]-q[2],q[2]-q[0]+q[3]-q[1]),q[0]+q[3])>0.0;
        int side=turn?1-hi.x:hi.x;
        gl_Position=ProjMat*ModelViewMat*vec4(side==0?(hi.y==0?q[0]:q[1]):(hi.y==0?q[2]:q[3]),1.0);
        fxP=vec3(us[side],float(hi.y),age);fxC.x=max(4.0,round(length((fxPath(o,0,0)-fxPath(o,0,1))*vec3(1.0,1.0,far))));
        return true;
    }
    if(k1.r==2){ // a shock over the floor
        float life=float(k2.r)/50.0,R=float(k5.b);if(age>=life)return true;
        vec2 p=(vec2(hi)*2.0-1.0)*(R+3.0);
        gl_Position=ProjMat*ModelViewMat*vec4(Position+vec3(p.x,0,p.y)*unit,1.0);
        fxP=vec3(p,max(.04,age/life));fxC.x=R;return true;
    }
    if(k1.r==3){ // the way down: piece 0 is the hole and its rim, the rest the light above it
        float dur=float(k7.g)/50.0+float(k7.b)/1.0,R=float(k5.b);if(age>=dur)return true;
        float open=age/.32,z=open<1.0?1.0-pow(1.0-open,3.0)*(1.0+.9*open):1.0;
        R=max(0.0,R*z*(1.0-pow(clamp((age-dur+.4)/.4,0.0,1.0),2.2)));if(R<.4)return true;
        int piece=bits&31;fxC=vec4(-Position/unit,R);
        if(piece==0){
            vec2 p=(vec2(hi)*2.0-1.0)*(R*1.75+9.0);
            gl_Position=ProjMat*ModelViewMat*vec4(Position+vec3(p.x,0,p.y)*unit,1.0);fxP=vec3(p,age);
        }else{
            float a0=float(piece-1)*6.2831853/20.0,a1=float(piece)*6.2831853/20.0,mid=(a0+a1)*.5;
            // Only behind the hole. The client sorts these quads by where the text is, so light on the near side
            // could be drawn before the hole, and what is drawn first hides what is behind it.
            if(dot(vec3(cos(mid),0,sin(mid)),Position)<=0.0)return true;
            float a=hi.x==1?a1:a0,r=fxEdge(a,R,age)+.4,h=hi.y==0?R*1.5:0.0;
            gl_Position=ProjMat*ModelViewMat*vec4(Position+vec3(cos(a)*r,h,sin(a)*r)*unit,1.0);fxP=vec3(a,h,age);fxA.w=1;
        }
        return true;
    }
    // A particle.
    int kind=k1.g,flags=k3.r;bool flat_=(flags&1)!=0,roll=(flags&2)!=0,rim=(flags&4)!=0,stream=(flags&8)!=0,aimed=(flags&16)!=0,longer=(flags&64)!=0;
    fxSeed=uint(bits)*2654435761u+uint(extra)*40503u+uint(k5.r*7+k6.b*13+kind*101);fxRand();
    const float TAU=6.2831853;
    float born=float(k2.b)/50.0*fxRand(),life=mix(float(k2.r),float(k2.g),fxRand())/50.0,a=age-born;if(a<0.0||a>=life)return true;
    float x=a/life,r1=fxRand(),r2=fxRand(),r3=fxRand(),r4=fxRand(),size=float(k6.b)/16.0*(kind==6?1.0:.7+.6*fxRand());
    float speed=float(k5.r)*2.0*((flags&32)!=0?1.0:.45+.75*fxRand()),az=fxRand()*TAU,cz=2.0*fxRand()-1.0,ra=sqrt(fxRand()),ph=fxRand()*TAU;
    int above=(bits>>20&15)|(extra>>5&7)<<4;
    float high=longer?4096.0:float(above),spread=float(k5.g)/100.0,radius=float(k5.b);
    vec2 e=vec2(bits&127,bits>>7&127)/63.0-1.0;vec3 d=vec3(e.x,1.0-abs(e.x)-abs(e.y),e.y);
    if(d.y<0.0)d.xz=(1.0-abs(d.zx))*vec2(d.x<0.0?-1.0:1.0,d.z<0.0?-1.0:1.0);
    d=normalize(d);vec3 ahead=d;
    vec3 p=vec3(0,high,0),rnd=vec3(sqrt(1.0-cz*cz)*cos(az),cz,sqrt(1.0-cz*cz)*sin(az));
    if(radius>0.0){float q=rim?.82+.22*ra:ra;p.xz+=vec2(cos(ph),sin(ph))*q*radius;}
    if(roll)d=vec3(cos(ph),.08,sin(ph));
    else if(flat_&&!aimed)d=vec3(cos(az),.1+.22*r1,sin(az));
    else{rnd-=d*dot(rnd,d);rnd=dot(rnd,rnd)<1e-6?vec3(1,0,0):normalize(rnd);float an=spread*1.75*sqrt(r2);d=d*cos(an)+rnd*sin(an);}
    if(!stream&&kind!=6&&!flat_)p+=rnd*size*1.1*r3+d*size*.8*r4;
    if(flat_)p+=d*size*(1.0+1.2*r4);
    if(flat_&&aimed)d.y=abs(d.y)*.4+.08;
    vec3 v=d*speed;if(longer)v+=ahead*dot(v,ahead)*(fxLong(above)-1.0);
    if(flat_||roll)p.y=clamp(p.y,.6,3.0);
    float up=roll?1.5+r1*4.0:float(k3.b)-128.0,grav=float(k4.r),air=a;
    if(grav>0.0){
        p.y=max(p.y,.6);float y=p.y-.6,t1=(v.y+sqrt(v.y*v.y+2.0*grav*y))/grav,v1=float(k4.g)/100.0*(grav*t1-v.y),t2=t1+2.0*v1/grav,h;
        if(a<t1){h=a;y=p.y+v.y*a-grav*a*a/2.0;}else if(a<t2){float b=a-t1;h=t1+b*.55;y=.6+v1*b-grav*b*b/2.0;}else{h=t1+(t2-t1)*.55;y=.6;}
        p=vec3(p.x+v.x*h,max(.6,y),p.z+v.z*h);air=min(a,t2);
    }else{
        float g=max(.001,float(k3.g)/20.0),f=(1.0-exp(-g*a))/g,vi=up/g,w=float(k4.b)/20.0*min(1.0,a*1.6);
        p+=vec3(v.x*f+(sin(a*(2.2+r3*2.0)+r1*TAU)-sin(r1*TAU))*w,vi*a+(v.y-vi)*f,v.z*f+(sin(a*(1.9+r4*2.0)+r2*TAU)-sin(r2*TAU))*w);
    }
    float g0=float(k6.r)/50.0,g1=float(k6.g)/50.0,s=mix(g0,g1,g1>g0?1.0-(1.0-x)*(1.0-x):x)*size,ang=0.0;
    int col,row=0,step_=int(x*4.2),z=8;
    if(kind<4){row=int(r1*4.0)&3;col=min(7,int(pow(x,1.2)*8.2));p.y=max(p.y,s*.42);}
    else if(kind==4){col=x<.3?0:x<.55?1:x<.8?2:3;step_=int(x*5.0);}
    else if(kind==5){col=x<.5?0:x<.8?1:2;step_=int(x*4.0)+(sin(a*30.0+r1*9.0)>.5?1:0);}
    else if(kind==6){col=min(3,int(x*4.0));step_=int(x*2.2);z=16;}
    else if(kind==9){col=x<.55?int(a*12.0+r1*3.0)%3:x<.75?3:x<.9?4:5;step_=int(x*3.2);}
    else{int n=k7.r;col=int(r1*float(n))%n;ang=round((r2*TAU+air*float(k7.b)*(r3<.5?-1.0:1.0)*(.6+r4))/(TAU/16.0))*TAU/16.0;step_=x>.85?2:x>.6?1:0;if(x>.86)s*=.6;}
    vec2 q=vec2(float(hi.x)-.5,.5-float(hi.y));float c=cos(ang),n=sin(ang);
    vec4 view=ModelViewMat*vec4(Position+(p-vec3(0,high,0))*unit,1.0);view.xy+=vec2(c*q.x-n*q.y,n*q.x+c*q.y)*s*unit;
    gl_Position=ProjMat*view;
    fxA.w=step_;fxB=ivec4(o+ivec2(col*z,2+row*8),z,0);fxP=vec3(hi,age);
    return true;
}
#endif
