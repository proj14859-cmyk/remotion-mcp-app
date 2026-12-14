import * as T from 'three';
import {RoundedBoxGeometry} from 'three/addons/geometries/RoundedBoxGeometry.js';
const scene=new T.Scene(),W=innerWidth,H=innerHeight;
scene.background=new T.Color('#bac8b1');
scene.fog=new T.Fog('#bac8b1',11,37);
const gl=new T.WebGLRenderer({antialias:true,preserveDrawingBuffer:true});
gl.setSize(W,H);gl.shadowMap.enabled=true;gl.shadowMap.type=T.PCFSoftShadowMap;gl.toneMapping=T.ACESFilmicToneMapping;gl.toneMappingExposure=1.13;
document.body.appendChild(gl.domElement);
const key=new T.DirectionalLight('#fff0c4',3.0);
key.position.set(-4.2,7.8,5.1);key.castShadow=true;key.shadow.mapSize.set(1024,1024);key.shadow.camera.left=-5;key.shadow.camera.right=5;key.shadow.camera.top=5;key.shadow.camera.bottom=-5;key.shadow.normalBias=.035;key.shadow.bias=-.00012;key.shadow.radius=4;
scene.add(key,new T.HemisphereLight('#fff0cf','#785753',1.32));
const edge=new T.DirectionalLight('#cae7eb',.9);edge.position.set(4,4,-5);scene.add(edge);
let rng=16741;
const random=()=>((rng=(Math.imul(rng,1664525)+1013904223)>>>0)/4294967296);
function texture(){
 const c=document.createElement('canvas');c.width=c.height=256;
 const ctx=c.getContext('2d'),d=ctx.createImageData(256,256);
 for(let i=0;i<d.data.length;i+=4){let v=115+random()*23;d.data.set([v,v,v,255],i)}ctx.putImageData(d,0,0);
 for(let i=0;i<165;i++){let x=random()*256,y=random()*256;ctx.fillStyle=i%2?'#53535344':'#e2e2e255';ctx.beginPath();ctx.ellipse(x,y,random()*1.55+.5,random()*2.9+.3,random()*6,0,Math.PI*2);ctx.fill()}
 for(let i=0;i<8;i++){let x=random()*256,y=random()*256;ctx.lineWidth=.84;ctx.strokeStyle='#3c3c3c39';for(let j=0;j<7;j++){ctx.beginPath();ctx.ellipse(x,y,12+j*2.95,7+j*1.45,1.14,.25,2.8);ctx.stroke()}}
 return new T.CanvasTexture(c)
}
const grain=texture();
const clay=(color,scale=.03)=>new T.MeshStandardMaterial({color,roughness:.86,bumpMap:scale?grain:null,bumpScale:scale});
const mesh=(ge,m,x,y,z,p=scene)=>{const a=new T.Mesh(ge,m);a.position.set(x,y,z);a.castShadow=a.receiveShadow=true;p.add(a);return a};
const box=(m,x,y,z,w,h,d,r=.10)=>mesh(new RoundedBoxGeometry(w,h,d,4,r),m,x,y,z);
const V=(x,y,z)=>new T.Vector3(x,y,z);
const ell=(m,x,y,z,a,b,c,p=scene)=>{
 const ge=new T.SphereGeometry(1,36,22), pos=ge.attributes.position;
 for(let i=0;i<pos.count;i++){const X=pos.getX(i),Y=pos.getY(i),Z=pos.getZ(i),s=1+.022*Math.sin(X*8+Y*5+Z*13)+.008*Math.cos(Y*17+X*8);pos.setXYZ(i,X*s,Y*s,Z*s)}ge.computeVertexNormals();
 const o=mesh(ge,m,x,y,z,p);o.scale.set(a,b,c);return o;
};
const floor=mesh(new T.PlaneGeometry(200,200),clay('#acbca3',0),0,-2.18,0);floor.rotation.x=-Math.PI/2;floor.castShadow=false;
// A compact, cutaway block. The specimen is mounted just in front of the cut face,
// with the above-ground branch progressively weaving back over the top.
box(clay('#919c7d'),0,-2.00,-.22,5.26,.34,3.14,.15);
const depth=2.42,cz=-.28,front=cz+depth/2;
box(clay('#78513b',.07),0,-1.38,cz,4.93,.82,depth,.15);
box(clay('#995e44',.07),0,-.80,cz+.015,4.91,.54,depth-.012,.13);
box(clay('#684638',.055),0,-.38,cz+.019,4.95,.44,depth,.11);
box(clay('#765844',.045),0,-.12,cz+.02,4.98,.25,depth+.012,.085);
const soil=[clay('#735341'),clay('#ac7d55'),clay('#513b32'),clay('#b98d62'),clay('#7d7650')];
for(let i=0;i<80;i++){
 let x=(random()-.5)*4.71,y=-.13-random()*1.57;
 if(Math.abs(x)<.68&&y> -1.55)continue;
 const v=.026+random()*.068;
 const peb=ell(soil[i%soil.length],x,y,front+.006,v,v*.56,v*.32);
 peb.rotation.z=(random()-.5)*2.3;
}
for(let i=0;i<49;i++){
 const x=(random()-.5)*4.75,z=cz+(random()-.5)*2.13,v=.04+random()*.086;
 ell(soil[i%soil.length],x,.02,z,v,v*.55,v*.65);
}
for(const [x,z] of [[-1.85,-.84],[1.67,-.91],[-2.05,.24],[1.95,.43]]){
 for(let i=0;i<4;i++){const blade=ell(clay(i%2?'#677654':'#8b975e'),x+(i-1.5)*.073,.096,z+(i%3)*.06,.049,.11+i*.019,.032);blade.rotation.z=(1.5-i)*.53}
}
const sx=-.24,sy=-.69,sz=1.05;
const coat=clay('#b17843',.072),rim=clay('#deab66',.027);
const shell=new T.Group();shell.position.set(sx,sy,sz);scene.add(shell);
const pod=new T.Group();pod.rotation.z=.26;shell.add(pod);
const halves=[];
for(const side of [-1,1]){
 const g=new T.Group();pod.add(g);
 const k=mesh(new T.SphereGeometry(1,40,28,side<0?-Math.PI/2:Math.PI/2,Math.PI),coat,0,0,0,g);
 k.scale.set(.447,.235,.177);
 ell(rim,0,0,0,.027,.227,.171,g);
 for(let i=0;i<9;i++){
  const y=(random()-.5)*.31, x=side*(.065+random()*.28);
  const z=.176*Math.sqrt(Math.max(0,1-x*x/.447**2-y*y/.235**2));
  ell(clay(i%2?'#98643b':'#d2985b'),x,y,z,.019+random()*.018,.010+random()*.006,.007,g);
 }
 halves.push([side,g]);
}
const skinLine=clay('#8f5a36',.015);
const seamPoints=new T.CatmullRomCurve3([V(0,-.19,.108),V(.025,-.088,.163),V(-.018,.013,.181),V(.012,.103,.164),V(0,.193,.102)]);
const seam=mesh(new T.TubeGeometry(seamPoints,24,.011,6,false),skinLine,0,0,0,pod);
const wetMat=new T.MeshStandardMaterial({color:'#63a9b5',roughness:.23,metalness:0});
const drop=ell(wetMat,0,0,0,.10,.146,.079);
const beads=Array.from({length:4},()=>ell(wetMat,0,0,0,.056,.055,.039));
const rootMat=clay('#ead5a3',.024),stemMat=clay('#6e8e49',.035),shootMat=clay('#94ab62',.032);
const rootPath=new T.CatmullRomCurve3([V(sx+.068,sy-.035,1.13),V(sx+.11,-.95,1.19),V(sx+.22,-1.14,1.185),V(sx+.10,-1.36,1.20),V(sx+.18,-1.48,1.201),V(sx+.36,-1.60,1.17)]);
const stemPath=new T.CatmullRomCurve3([V(sx+.018,sy+.03,1.15),V(sx-.25,-.44,1.19),V(sx-.41,-.15,1.22),V(sx-.34,.19,1.16),V(sx-.11,.57,.95),V(sx+.14,.96,.73),V(sx+.41,1.28,.64),V(sx+.50,1.63,.62)]);
const sprout=new T.Group();scene.add(sprout);
const cotys=[];
for(const side of [-1,1]){
 const hinge=new T.Group();sprout.add(hinge);
 const lamina=ell(side<0?shootMat:clay('#75964e',.031),side*.294,.018,0,.35,.093,.164,hinge);
 lamina.rotation.z=side*.17;
 const veinPath=new T.CatmullRomCurve3([V(side*.055,.067,.01),V(side*.25,.124,.035),V(side*.47,.124,.025),V(side*.59,.094,.012)]);
 mesh(new T.TubeGeometry(veinPath,17,.008,6,false),clay('#a9b97b',.015),0,0,0,hinge);
 cotys.push([side,hinge]);
}
const blank=new T.BufferGeometry();
const root=mesh(blank,rootMat,0,0,0), stem=mesh(blank,stemMat,0,0,0);
const tiny=[.42,.62,.75].map((u,i)=>{const p=rootPath.getPointAt(u),sg=i%2?-1:1;
 return {curve:new T.CatmullRomCurve3([p,V(p.x+sg*.10,p.y-.06,p.z+.03),V(p.x+sg*(.23+i*.036),p.y-.17,p.z+.036),V(p.x+sg*(.28+i*.04),p.y-.172,p.z+.023)]),obj:mesh(blank,rootMat,0,0,0)}
});
function grow(o,path,amount,start,tip){
 o.visible=amount>.009;if(!o.visible)return;
 const rows=32, sides=12,verts=[],inds=[];
 for(let i=0;i<=rows;i++){
  const u=i/rows*amount,p=path.getPointAt(u),t=path.getTangentAt(Math.min(u,.9999)).normalize(),n=new T.Vector3().crossVectors(t,V(0,0,1)).normalize(),b=new T.Vector3().crossVectors(t,n).normalize();
  const rad=(start*(1-u)**.7+tip)*Math.min(1,.12+(rows-i)*.32);
  for(let j=0;j<sides;j++){
   const a=j/sides*2*Math.PI;
   verts.push(p.x+rad*(n.x*Math.cos(a)+b.x*Math.sin(a)),p.y+rad*(n.y*Math.cos(a)+b.y*Math.sin(a)),p.z+rad*(n.z*Math.cos(a)+b.z*Math.sin(a)));
   if(i>0){const q=(i-1)*sides+j,k=(i-1)*sides+(j+1)%sides;inds.push(q,k,q+sides,k,k+sides,q+sides);}
  }
 }
 const geometry=new T.BufferGeometry(); geometry.setAttribute('position',new T.Float32BufferAttribute(verts,3));geometry.setIndex(inds);geometry.computeVertexNormals();
 // Both animated tubes use outward winding (and retain consistent thickness in side views).
 if(o.geometry!==blank)o.geometry.dispose();o.geometry=geometry;
}
const cam=new T.PerspectiveCamera(34,W/H,.1,50);
const clamp=(x)=>Math.min(1,Math.max(0,x));
const easing=(a,b,x)=>{let t=clamp((x-a)/(b-a));return t*t*(3-2*t)};
function frame(ct){
 const t=Math.min(7.999,Math.floor(ct*15+1e-5)/15);
 const wet=easing(.85,1.98,t),split=easing(2.12,2.64,t);
 shell.scale.set(1+wet*.12,1+wet*.13,1+wet*.085);
 for(const [side,half] of halves){half.position.x=side*split*.102;half.rotation.z=-side*split*.12;}
 seam.visible=t<2.18;
 const falling=clamp((t-.24)/.93);
 drop.visible=t>=.24&&t<1.18;
 drop.position.set(sx-.28+.28*falling+(1-falling)*.12*Math.sin(falling*3),1.49-2.04*falling**1.8,1.23);
 drop.scale.set(.099-.016*falling,.124+.062*falling,.084);
 for(let i=0;i<beads.length;i++){
  const q=clamp((t-1.17-i*.024)/.41),a=i*Math.PI*.52+.35;
  beads[i].visible=t>1.17+i*.024&&q<.98;
  beads[i].position.set(sx+.26*q*Math.cos(a),sy+.13+.19*Math.sin(q*Math.PI)-.11*q,1.222+.12*q*Math.sin(a));
  beads[i].scale.setScalar(.046*(1-q)+.006);
 }
 const rp=easing(2.33,4.55,t);grow(root,rootPath,rp,.050,.012);
 for(let i=0;i<tiny.length;i++){const o=tiny[i];grow(o.obj,o.curve,easing(3.53+i*.27,5.6+i*.19,t),.013,.003)}
 const sp=easing(3.88,6.42,t);grow(stem,stemPath,sp,.068,.018);
 sprout.visible=sp>.38;
 sprout.position.copy(stemPath.getPointAt(sp));
 sprout.rotation.set(-.18,.15,.28*(1-easing(5.3,6.5,t)));
 const unfold=easing(6.03,7.34,t);
 const recoil=Math.sin((t-7.28)*22)*.068*Math.exp(-(t-7.28)*8)*(t>7.28?1:0);
 for(const [s,h] of cotys){h.rotation.z=s*(1.40*(1-unfold)+recoil);h.rotation.y=s*.12;h.rotation.x=.38*unfold;h.scale.setScalar(easing(4.94,6.43,t)*.84+.13);}
 const lift=easing(4.25,7.55,ct);
 cam.position.set(1.9-.56*lift,2.03+lift*.31,9.25+.23*lift-.31*easing(.35,2.40,ct));cam.lookAt(-.075,-.30+lift*.34,.36);
 gl.render(scene,cam);
}
window.frame=frame;frame(0);window.ready=true;
