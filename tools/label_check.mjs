// 融合版地图标牌复核：牌子离飞线多远、压不压别的牌子 / 矿点、引线穿不穿线。地图大小、矿点坐标或 MapTags.vue 的 SPREAD 改了就跑一遍。
// 1) 无头 Chrome --dump-dom 打开 ?mock=1&still=1&layout=fusion 存成 dom.html（从里面取各矿点的像素坐标）
// 2) SPREAD 那张表存成 spread.json（{"矿编码":["bottom",14,18],…,"hq":[…]}）
// 3) node tools/label_check.mjs dom.html spread.json；每行后面没有 ★ 就是没冲突
import fs from 'fs'
const dom=fs.readFileSync(process.argv[2],'utf8')
const N={'652201028630':'哈密能源','652923021494':'天山俄矿','652923021507':'夏阔坦','654226009814':'赛尔六矿','654226019550':'红山能源','610301006605':'郭家河','620823009201':'新安','620823009202':'百贯沟','620823009203':'张双楼','110201801000':'森泰','141026014453':'玉华',hq:'集团调度中心'}
const A={}
for(const m of dom.matchAll(/class="tag[^"]*" data-k="([^"]*)" style="left: ([\d.]+)px; top: ([\d.]+)px/g))A[m[1]]=[+m[2],+m[3]]
const keys=Object.keys(N), H=28
const W=Object.fromEntries(keys.map(k=>[k,k==='hq'?112:N[k].length*15+81]))
const hq=A.hq
const curve=(p,q)=>{const c=[(p[0]+q[0])/2-(p[1]-q[1])*.2,(p[1]+q[1])/2-(q[0]-p[0])*.2];const o=[];for(let i=0;i<=120;i++){const t=i/120;o.push([(1-t)**2*p[0]+2*t*(1-t)*c[0]+t*t*q[0],(1-t)**2*p[1]+2*t*(1-t)*c[1]+t*t*q[1]])}return o}
const lines=Object.fromEntries(keys.filter(k=>k!=='hq').map(k=>[k,curve(A[k],hq)]))
const GAP={left:13,right:13,top:9,bottom:9}
const box=(k,d,dx,dy)=>{const r=k==='hq'?7:5.5,g=r+GAP[d],[x,y]=A[k],w=W[k];const p={right:[g,0],left:[-g,0],top:[0,-g],bottom:[0,g]}[d];const ax=x+p[0]+dx,ay=y+p[1]+dy
 const b={right:[ax,ay-H/2],left:[ax-w,ay-H/2],top:[ax-w/2,ay-H],bottom:[ax-w/2,ay]}[d];return{x0:b[0],y0:b[1],x1:b[0]+w,y1:b[1]+H,ax,ay}}
const seg=(a,b,n=24)=>Array.from({length:n+1},(_,i)=>[a[0]+(b[0]-a[0])*i/n,a[1]+(b[1]-a[1])*i/n])
const dist=(b,p)=>Math.hypot(Math.max(b.x0-p[0],0,p[0]-b.x1),Math.max(b.y0-p[1],0,p[1]-b.y1))
const ov=(a,b,g)=>Math.max(0,Math.min(a.x1,b.x1)+g-Math.max(a.x0,b.x0))*Math.max(0,Math.min(a.y1,b.y1)+g-Math.max(a.y0,b.y0))
const cross=(a,b,c,d)=>{const f=(p,q,r)=>(q[0]-p[0])*(r[1]-p[1])-(q[1]-p[1])*(r[0]-p[0]);return f(a,b,c)*f(a,b,d)<0&&f(c,d,a)*f(c,d,b)<0}
const FIX=[{x0:440,y0:200,x1:572,y1:246},{x0:1340,y0:712,x1:1460,y1:890},{x0:440,y0:850,x1:830,y1:892}]
function solo(k,d,dx,dy){const b=box(k,d,dx,dy);let c=0,hit=[]
 if(b.x0<446||b.x1>1448||b.y0<236||b.y1>846)return 1e9
 for(const f of FIX)if(ov(b,f,4))return 1e9
 for(const j in lines){let m=1e9;for(const p of lines[j])m=Math.min(m,dist(b,p));if(m<7)c+=(7-m)*60}
 for(const j of keys){if(j===k)continue;const m=dist(b,A[j]);if(m<26)c+=(26-m)*40}
 const me=dist(b,A[k]);if(me<12)c+=(12-me)*60
 for(const j in lines){if(j===k)continue;const L=lines[j];for(let i=0;i<120;i++)if(cross(A[k],[b.ax,b.ay],L[i],L[i+1])){c+=40;break}}
 for(const j of keys){if(j===k)continue;for(const p of seg(A[k],[b.ax,b.ay]))if(Math.hypot(p[0]-A[j][0],p[1]-A[j][1])<16){c+=250;break}
  if(dist(b,A[j])<me)c+=220}
 const len=Math.hypot(b.ax-A[k][0],b.ay-A[k][1]);return c+len*1.0+(len>55?(len-55)*2.5:0)+(len<18?(18-len)*4:0)}
const T=JSON.parse(fs.readFileSync(process.argv[3],'utf8'))
const B=Object.fromEntries(keys.map(k=>[k,box(k,...T[k])]))
for(const k of keys){const b=B[k];let m=1e9,w='';for(const j in lines)for(const p of lines[j]){const d=dist(b,p);if(d<m){m=d;w=N[j]}}
 let x=[];for(const j in lines){if(j===k)continue;const L=lines[j];for(let i=0;i<120;i++)if(cross(A[k],[b.ax,b.ay],L[i],L[i+1])){x.push(N[j]);break}}
 let o=[];for(const j of keys)if(j!==k&&ov(b,B[j],6))o.push(N[j])
 let pt=[];for(const j of keys)if(j!==k&&dist(b,A[j])<16)pt.push(N[j]+Math.round(dist(b,A[j])))
 let lb=[];for(const j of keys)if(j!==k)for(const p of seg(A[j],[B[j].ax,B[j].ay]))if(dist(b,p)<4){lb.push(N[j]);break}
 console.log(N[k].padEnd(7,'　'),`框${[b.x0,b.y0,b.x1,b.y1].map(Math.round)} 离飞线${m.toFixed(0)}(${w}) 引线长${Math.hypot(b.ax-A[k][0],b.ay-A[k][1]).toFixed(0)} 引线穿:${x.join('、')||'无'}`,o.length?'★压牌:'+o:'',pt.length?'★近点:'+pt:'',lb.length?'★被引线穿:'+lb:'')}
