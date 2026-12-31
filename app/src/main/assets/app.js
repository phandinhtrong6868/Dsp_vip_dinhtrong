const SR=44100, EQF=[31,50,80,125,200,315,500,800,1250,2000,3150,5000,8000,12500,16000];
const EQL=['31','50','80','125','200','315','500','800','1.25k','2k','3.15k','5k','8k','12.5k','16k'];
const EQM=[
  [0,0,0,0,0,0,0,0,0,0,0,0,0,0,0],[8,10,8,5,2,0,0,0,0,0,1,2,3,2,1],
  [-4,-3,-2,0,2,4,5,6,6,5,4,2,0,-1,-2],[4,5,4,2,0,-1,0,2,3,4,4,5,6,5,4],
  [10,12,9,4,0,-2,-3,-2,0,2,4,6,8,7,5],[6,5,3,1,-2,-3,-1,2,4,5,6,5,4,3,2],
  [2,3,3,2,1,0,1,2,3,4,3,4,5,4,3],[-8,-6,-4,-1,1,2,2,2,1,0,-1,-2,-3,-4,-5]
];
let S={mode:1,vol:65,mute:0,pre:0,loud:1,sweet:1,exc:35,cmp:40,bx:-15,by:15,wid:100,bal:0,eq:Array(15).fill(0),sub:45,xl:150,xh:150,slp:24,gb:0,gm:-2,muteB:0,muteM:0,invM:0,dL:0,dR:0,test:0,tfreq:150,p:0};
let lnk=true, eqOpen=false, seeking=false, dragPad=false, ipLoaded=false;
let libAll=[], libVis=[], libDirs=['Tất cả'], curDir='Tất cả', curUri='', libOpen=true;

eqList.innerHTML = EQL.map((lb,i)=>`<div class="eqR"><div class="eqF">${lb}</div><button class="b sb" onclick="nEq(${i},-1)">−</button><input type="range" id="eq${i}" min="-24" max="24" step="1" value="0" oninput="sEq(${i},+this.value)"><button class="b sb" onclick="nEq(${i},1)">+</button><div class="eqV" id="ev${i}">0.0</div></div>`).join('');

const fmt=s=>Math.floor(s/60)+':'+String(Math.floor(s%60)).padStart(2,'0');
const esc=s=>String(s).replace(/[&<>"']/g,m=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[m]));
const s2f=v=>Math.round(40*Math.pow(100,v/1000)/5)*5;
const f2s=f=>Math.round(1000*Math.log(Math.max(40,Math.min(4000,f))/40)/Math.log(100));

function loadLib(){
  try{
    let r=JSON.parse(AndroidDSP.scanLib());
    if(!r.perm){
      libCnt.innerText='Chưa cấp quyền';
      libDirsBox.innerHTML='';
      libBox.innerHTML='<div style="text-align:center;padding:14px"><button class="b on" onclick="AndroidDSP.askAudioPerm()">Cấp quyền đọc nhạc trong máy</button></div>';
      return;
    }
    libAll=r.items||[];
    let s=new Set(['Tất cả']);
    libAll.forEach(x=>{if(x.d)s.add(x.d)});
    libDirs=Array.from(s);
    if(!s.has(curDir)) curDir='Tất cả';
    drawDirs(); drawLib();
  }catch(e){}
}
function drawDirs(){
  libDirsBox.innerHTML=libDirs.map((d,i)=>`<button class="b${d===curDir?' on':''}" style="white-space:nowrap;flex-shrink:0" onclick="selDir(${i})">${esc(d)}</button>`).join('');
}
function selDir(i){curDir=libDirs[i]||'Tất cả'; drawDirs(); drawLib()}
function drawLib(){
  let q=(qLib.value||'').trim().toLowerCase();
  libVis=libAll.filter(x=>(curDir==='Tất cả'||x.d===curDir)&&(!q||x.n.toLowerCase().includes(q)||x.a.toLowerCase().includes(q)||x.d.toLowerCase().includes(q)));
  libCnt.innerText=libVis.length+' bài';
  if(!libVis.length){
    libBox.innerHTML='<div style="text-align:center;color:#6d7b94;font-size:12px;padding:14px">Không có bài nhạc nào</div>';
    return;
  }
  libBox.innerHTML=libVis.map((x,i)=>`<div class="sRow${x.uri===curUri?' act':''}" onclick="playLib(${i})"><div class="sInfo"><div class="sN">${esc(x.n)}</div><div class="sM">${esc(x.d)}${x.a?' • '+esc(x.a):''}</div></div><div class="sT">${fmt(x.t)}</div></div>`).join('');
}
function playLib(i){
  if(!libVis[i])return;
  curUri=libVis[i].uri;
  AndroidDSP.playIds(libVis.map(x=>x.id).join(','), i);
  drawLib();
}
function togLib(){libOpen=!libOpen; libWrap.style.display=libOpen?'block':'none'; bLibT.innerText=libOpen?'Thu gọn':'Mở danh sách'}

function bqP(fc,dB,Q){if(Math.abs(dB)<.05)return[1,0,0,0,0];let A=Math.pow(10,dB/40),w=2*Math.PI*fc/SR,c=Math.cos(w),a=Math.sin(w)/(2*Q),a0=1+a/A;return[(1+a*A)/a0,(-2*c)/a0,(1-a*A)/a0,(-2*c)/a0,(1-a/A)/a0]}
function bqLS(fc,dB){if(Math.abs(dB)<.05)return[1,0,0,0,0];let A=Math.pow(10,dB/40),w=2*Math.PI*fc/SR,c=Math.cos(w),a=Math.sin(w)*.70711,b=2*Math.sqrt(A)*a,a0=(A+1)+(A-1)*c+b;return[A*((A+1)-(A-1)*c+b)/a0,2*A*((A-1)-(A+1)*c)/a0,A*((A+1)-(A-1)*c-b)/a0,-2*((A-1)+(A+1)*c)/a0,((A+1)+(A-1)*c-b)/a0]}
function bqHS(fc,dB){if(Math.abs(dB)<.05)return[1,0,0,0,0];let A=Math.pow(10,dB/40),w=2*Math.PI*fc/SR,c=Math.cos(w),a=Math.sin(w)*.70711,b=2*Math.sqrt(A)*a,a0=(A+1)-(A-1)*c+b;return[A*((A+1)+(A-1)*c+b)/a0,-2*A*((A-1)+(A+1)*c)/a0,A*((A+1)+(A-1)*c-b)/a0,2*((A-1)-(A+1)*c)/a0,((A+1)-(A-1)*c-b)/a0]}
function bqL(fc){let w=2*Math.PI*fc/SR,c=Math.cos(w),a=Math.sin(w)/1.41421,a0=1+a;return[((1-c)/2)/a0,(1-c)/a0,((1-c)/2)/a0,(-2*c)/a0,(1-a)/a0]}
function bqH(fc){let w=2*Math.PI*fc/SR,c=Math.cos(w),a=Math.sin(w)/1.41421,a0=1+a;return[((1+c)/2)/a0,-(1+c)/a0,((1+c)/2)/a0,(-2*c)/a0,(1-a)/a0]}
function m2(c,f){let w=2*Math.PI*f/SR,cw=Math.cos(w),sw=Math.sin(w),c2=Math.cos(2*w),s2=Math.sin(2*w);let nr=c[0]+c[1]*cw+c[2]*c2,ni=-c[1]*sw-c[2]*s2,dr=1+c[3]*cw+c[4]*c2,di=-c[3]*sw-c[4]*s2;return(nr*nr+ni*ni)/(dr*dr+di*di)}

function drawPad(){
  const cv=pad, x=cv.getContext('2d'), W=cv.width, cx=W/2, cy=W/2, R=cx-16;
  x.clearRect(0,0,W,W);
  let g=x.createRadialGradient(cx,cy,10,cx,cy,R); g.addColorStop(0,'#1b2436'); g.addColorStop(1,'#0d121c');
  x.fillStyle=g; x.beginPath(); x.arc(cx,cy,R,0,2*Math.PI); x.fill();
  x.strokeStyle='#2a354d'; x.lineWidth=1;
  [0.33,0.66,1].forEach(k=>{x.beginPath();x.arc(cx,cy,R*k,0,2*Math.PI);x.stroke()});
  x.beginPath(); x.moveTo(cx-R,cy); x.lineTo(cx+R,cy); x.moveTo(cx,cy-R); x.lineTo(cx,cy+R); x.stroke();
  x.fillStyle='#8fa0bc'; x.font='bold 10px sans-serif'; x.textAlign='center';
  x.fillText('SÔI ĐỘNG',cx,24); x.fillText('DỊU ÊM',cx,W-16);
  x.textAlign='left'; x.fillStyle='#ff9e4a'; x.fillText('ẤM',16,cy+4);
  x.textAlign='right'; x.fillStyle='#5bc8ff'; x.fillText('SÁNG',W-16,cy+4);
  let px=cx+(S.bx/100)*R, py=cy-(S.by/100)*R;
  let grd=x.createRadialGradient(px,py,2,px,py,24); grd.addColorStop(0,'rgba(0,230,153,0.65)'); grd.addColorStop(1,'rgba(0,230,153,0)');
  x.fillStyle=grd; x.beginPath(); x.arc(px,py,24,0,2*Math.PI); x.fill();
  x.fillStyle='#00ffb0'; x.strokeStyle='#fff'; x.lineWidth=2.5;
  x.beginPath(); x.arc(px,py,9,0,2*Math.PI); x.fill(); x.stroke();
  let t1=S.bx<-10?'Ấm '+(-S.bx)+'%':(S.bx>10?'Sáng '+S.bx+'%':'Cân bằng');
  let t2=S.by>10?'Sôi động '+S.by+'%':(S.by<-10?'Dịu '+(-S.by)+'%':'Phẳng');
  bsT.innerText=t1+' • '+t2;
}
function padMove(e){
  const r=pad.getBoundingClientRect(), cx=r.width/2, cy=r.height/2, R=cx-16;
  let nx=(e.clientX-r.left-cx)/R, ny=-(e.clientY-r.top-cy)/R;
  let d=Math.hypot(nx,ny); if(d>1){nx/=d; ny/=d}
  S.bx=Math.round(nx*100); S.by=Math.round(ny*100);
  AndroidDSP.setParam('bx',String(S.bx)); AndroidDSP.setParam('by',String(S.by)); rnd();
}
pad.onpointerdown=e=>{dragPad=true; pad.setPointerCapture(e.pointerId); padMove(e)};
pad.onpointermove=e=>{if(dragPad)padMove(e)};
pad.onpointerup=()=>{dragPad=false};
function rstBs(){S.bx=0;S.by=0;AndroidDSP.setParam('bx','0');AndroidDSP.setParam('by','0');rnd()}

function draw(){
  const cv=gr, x=cv.getContext('2d'), W=cv.width, H=cv.height;
  x.clearRect(0,0,W,H);
  const xf=f=>W*Math.log10(f/20)/3, yd=d=>H*(18-d)/48;
  x.strokeStyle='#1d2535'; x.lineWidth=1; x.fillStyle='#596882'; x.font='10px sans-serif';
  [30,60,100,200,500,1000,2000,5000,10000].forEach(f=>{let p=xf(f);x.beginPath();x.moveTo(p,0);x.lineTo(p,H);x.stroke();x.fillText(f>=1e3?(f/1e3)+'k':f,p+2,H-3)});
  [12,0,-12,-24].forEach(d=>{let p=yd(d);x.strokeStyle=d===0?'#324059':'#19202e';x.beginPath();x.moveTo(0,p);x.lineTo(W,p);x.stroke();x.fillText((d>0?'+':'')+d,2,p-2)});
  const cs=EQF.map((f,i)=>bqP(f,S.eq[i]*0.5,2.15));
  if(S.bx||S.by){let tx=S.bx/100,ty=S.by/100; cs.push(bqLS(220,-4.5*tx+4.5*ty),bqP(1100,-3*ty,.9),bqHS(3800,4.5*tx+4*ty))}
  if(S.sweet){cs.push(bqP(3200,-2.5,1.6),bqP(220,1.5,1.2))}
  if(S.loud){let sc=1-S.vol/100; sc*=sc; cs.push(bqLS(75,7.5*sc),bqHS(9500,4.5*sc))}
  const sbC=bqH(S.sub), lpC=bqL(S.xl), hpC=bqH(S.xh), em=f=>cs.reduce((a,c)=>a*m2(c,f),1);
  function tr(col,fn){x.strokeStyle=col;x.lineWidth=2.2;x.beginPath();for(let i=0;i<=W;i+=2){let f=20*Math.pow(1000,i/W),y=yd(Math.max(-32,Math.min(18,fn(f))));i?x.lineTo(i,y):x.moveTo(i,y)}x.stroke()}
  if(S.mode===0) tr('#00e699',f=>10*Math.log10(em(f)+1e-9)+S.pre);
  else{
    if(!S.muteB) tr('#ff8c2b',f=>10*Math.log10(em(f)*(S.sub>20?m2(sbC,f):1)*m2(lpC,f)*(S.slp===24?m2(lpC,f):1)+1e-9)+S.gb+S.pre);
    if(!S.muteM) tr('#29b6f6',f=>10*Math.log10(em(f)*m2(hpC,f)*(S.slp===24?m2(hpC,f):1)+1e-9)+S.gm+S.pre);
  }
}

function rnd(){
  vol.value=S.vol; vT.innerText=S.vol+'%'; pre.value=S.pre; prT.innerText=(S.pre>0?'+':'')+S.pre+' dB';
  bMut.className='b'+(S.mute?' r':''); bMut.innerText=S.mute?'ĐANG MUTE':'MUTE';
  bLd.className='b'+(S.loud?' on':''); bSw.className='b'+(S.sweet?' on':'');
  exc.value=S.exc; exT.innerText=S.exc+'%'; cmp.value=S.cmp; cmT.innerText=S.cmp+'%';
  m0.className='b'+(S.mode===0?' on':''); m1.className='b'+(S.mode===1?' on':'');
  stC.style.display=S.mode===0?'block':'none'; xoC.style.display=S.mode===1?'block':'none';
  for(let i=0;i<4;i++) document.getElementById('p'+i).className='b'+(S.p===i?' on':'');
  for(let i=0;i<15;i++){let v=S.eq[i]*0.5; document.getElementById('eq'+i).value=S.eq[i]; document.getElementById('ev'+i).innerText=(v>0?'+':'')+v.toFixed(1)}
  wid.value=S.wid; wdT.innerText=S.wid+'%'; bal.value=S.bal; blT.innerText=S.bal===0?'Giữa':(S.bal<0?'Trái '+(-S.bal):'Phải '+S.bal);
  xl.value=f2s(S.xl); xlT.innerText=S.xl+'Hz'; xh.value=f2s(S.xh); xhT.innerText=S.xh+'Hz';
  sub.value=S.sub; sbT.innerText=S.sub<=20?'Tắt':S.sub+'Hz';
  gb.value=S.gb; gbT.innerText=(S.gb>0?'+':'')+S.gb+'dB'; gm.value=S.gm; gmT.innerText=(S.gm>0?'+':'')+S.gm+'dB';
  bSlp.innerText=S.slp+'dB'; bLnk.className='b'+(lnk?' on':'');
  mbB.className='b'+(S.muteB?' r':' on'); mbB.innerText=S.muteB?'TẮT':'BẬT';
  mmB.className='b'+(S.muteM?' r':' on'); mmB.innerText=S.muteM?'TẮT':'BẬT';
  ivB.className='b'+(S.invM?' bl':''); ivB.innerText=S.invM?'180° Đảo':'0° Thuận'; ivT.innerText=S.invM?'180°':'0°';
  dL.value=S.dL; dLT.innerText=(S.dL*0.1).toFixed(1)+' ms ('+Math.round(S.dL*3.43)+' cm)';
  dR.value=S.dR; dRT.innerText=(S.dR*0.1).toFixed(1)+' ms ('+Math.round(S.dR*3.43)+' cm)';
  for(let i=0;i<4;i++) document.getElementById('t'+i).className='b'+(S.test===i?' on':'');
  tfR.style.display=S.test===1?'block':'none'; tf.value=S.tfreq; tfT.innerText=S.tfreq+'Hz';
  drawPad(); draw();
}

function applyIp(){AndroidDSP.setIp(ipIn.value); alert('Đã lưu IP ESP32: '+ipIn.value)}
function sV(k,v){S[k]=v;AndroidDSP.setParam(k,String(v));rnd()}
function nV(k,d,mn,mx){sV(k,Math.max(mn,Math.min(mx,S[k]+d)))}
function tog(k){S[k]=S[k]?0:1;AndroidDSP.setParam(k,String(S[k]));rnd()}
function sEq(i,v){S.eq[i]=v;AndroidDSP.setParam('eq'+i,String(v));rnd()}
function nEq(i,d){sEq(i,Math.max(-24,Math.min(24,S.eq[i]+d)))}
function eqM(m){S.eq=EQM[m].slice();AndroidDSP.setParam('eqall',S.eq.join(','));rnd()}
function togEqBox(){eqOpen=!eqOpen;eqList.style.display=eqOpen?'block':'none';bEqT.innerText=eqOpen?'Thu gọn':'Mở 15 cần'}
function tLnk(){lnk=!lnk;if(lnk){S.xh=S.xl;AndroidDSP.setParam('xh',String(S.xh))}rnd()}
function tSlp(){S.slp=S.slp===24?12:24;AndroidDSP.setParam('slp',String(S.slp));rnd()}
function sXo(k,v){v=Math.max(40,Math.min(4000,v));S[k]=v;if(lnk){S.xl=S.xh=v;AndroidDSP.setParam('xl',String(v));AndroidDSP.setParam('xh',String(v))}else AndroidDSP.setParam(k,String(v));rnd()}
function nXo(k,d){sXo(k,S[k]+d)}
function sT(m){S.test=m;AndroidDSP.setParam('test',String(m));rnd()}
function sTF(f){S.tfreq=f;AndroidDSP.setParam('tfreq',String(f));rnd()}
function ldP(i){AndroidDSP.loadP(i);syncAll()}
function svP(){AndroidDSP.saveP(S.p);alert('Đã lưu vào Preset P'+(S.p+1))}

function syncAll(){
  let d=JSON.parse(AndroidDSP.getState());
  Object.assign(S,d); if(!ipLoaded){ipIn.value=d.ip;ipLoaded=true}
  upLive(d); rnd();
}
function upLive(d){
  st.className='bg'+(d.on?' on':''); st.innerText=d.on?'ĐÃ KẾT NỐI':'MẤT KẾT NỐI';
  clp.style.display=d.clip?'inline-block':'none';
  inf.innerText=`Đệm ESP32: ${d.buf}% | Nhiệt độ: ${d.t} | Độ ẩm: ${d.h}`;
  tName.innerText=d.trk; btnP.innerText=d.play?'⏸ Tạm dừng':'▶ Phát';
  tCur.innerText=fmt(d.cur); tTot.innerText=fmt(d.tot);
  if(!seeking && d.tot>0) sk.value=Math.floor(d.cur*1000/d.tot);
  let nu=AndroidDSP.getCurUri();
  if(nu!==curUri){curUri=nu; drawLib()}
}
syncAll();
loadLib();
setInterval(()=>{try{upLive(JSON.parse(AndroidDSP.getState()))}catch(e){}},500);
