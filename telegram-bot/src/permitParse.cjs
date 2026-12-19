// Copy of the OSL Map planner's permit parser: /mnt/project-files/permits/parser/permitParse.js (19.12.2026). Do not edit here.
/* ---------- Local permit reader: state, number, dates, size, weight and route tables, without Claude ---------- */
const PARSE_STATES=[
 ['AR','Arkansas',/Arkansas Department of Transportation/i],['CT','Connecticut',/State of Connecticut/i],
 ['GA','Georgia',/GEORGIA SINGLE TRIP PERMIT|Georgia Department of Transportation/i],['IL','Illinois',/Illinois Department of Transportation|Illinois OS\/OW Permit/i],
 ['IN','Indiana',/Indiana Department of Revenue/i],['MA','Massachusetts',/Massachusetts|MassDOT/i],
 ['MO','Missouri',/Missouri Department of Transportation|MoDOT Permit/i],['NC','North Carolina',/North Carolina DOT|NC Department of Transportation/i],
 ['NH','New Hampshire',/State of New Hampshire/i],['OH','Ohio',/STATE OF OHIO|Ohio Department of Transportation/i],
 ['PA','Pennsylvania',/PennDOT|Pennsylvania Department of Transportation/i],['SC','South Carolina',/SOUTH CAROLINA DEPARTMENT OF TRANSPORTATION/i],
 ['TX','Texas',/Texas Oversize\/Overweight|TxDMV|Texas Department of Motor Vehicles/i],['WI','Wisconsin',/Wisconsin Department of Transportation/i],
 ['WV','West Virginia',/WEST VIRGINIA DIVISION OF HIGHWAYS/i],
 ['CA','California',/STATE OF CALIFORNIA\W+DEPARTMENT OF TRANSPORTATION/i],['IA','Iowa',/iowadot\.gov|Iowa Department of Transportation/i],
 ['MI','Michigan',/Lansing, Michigan|Michigan Department of Transportation/i],['NE','Nebraska',/State of Nebraska Department of Transportation/i],
 ['NV','Nevada',/^\s*Nevada\b[\s\S]{0,80}Department of Transportation/im],['UT','Utah',/UTAH DEPARTMENT OF TRANSPORTATION/i],
 ['WY','Wyoming',/State of Wyoming/i],['OR','Oregon',/oregonorion\.com|Oregon Department of Transportation/i]];
const P_VAL=String.raw`(\d{1,3}\s*(?:'|ft)\s*(?:\d{1,2}(?:\.\d+)?\s*(?:"|''|in)?)?|\d{1,3}-\d\d|LEGAL)`;
const P_DATE=String.raw`(\d{1,2}\/\d{1,2}\/\d{4})`;
const P_ROW=String.raw`^\s*${P_VAL}(?:\s{2,}${P_VAL})+`;
function parsePermit(t){
 const L=t.split('\n'),head=t.slice(0,4000);
 const st=PARSE_STATES.find(s=>s[2].test(head))||[];
 const code=st[0]||'';
 const g=(re,s=t)=>{const m=s.match(re);return m?m.slice(1):null};
 const cols=l=>l.trim().split(/\s{3,}/);
 const clean=v=>v==null?'':String(v).replace(/\s+/g,' ').replace(/''/g,'"').trim();
 // value after "Label:" on the same line, else at the start of the next line
 const lab=(re)=>{for(let i=0;i<L.length;i++){const m=L[i].match(new RegExp(re.source+String.raw`\s*`+P_VAL,'i'));if(m)return clean(m[m.length-1]);
   if(re.test(L[i])&&!new RegExp(re.source+String.raw`\s*\S`,'i').test(L[i].replace(/\s+$/,''))||re.test(L[i])&&new RegExp(re.source+String.raw`\s{3,}[A-Z]`,'i').test(L[i])){const n=(L[i+1]||'').match(new RegExp('^\\s*'+P_VAL,'i'));if(n)return clean(n[1])}}return ''};
 const num=re=>{const m=t.match(re);return m?m[1].replace(/\s+lb.*$/i,'').trim():''};
 // a row of values printed right before or after a row of labels
 const grid=(labels,near=[1,-1,2,3])=>{for(let i=0;i<L.length;i++){const c=cols(L[i]);const idx=labels.map(x=>c.findIndex(y=>x.test(y)));if(idx.some(k=>k<0))continue;
   for(const d of near){const r=L[i+d];if(r&&new RegExp(P_ROW,'i').test(r)){const v=cols(r);return {idx,v,labels:c}}}}return null};
 let r={state:st[1]||'',state_code:code,permit_no:'',valid_from:'',valid_to:'',width:'',height:'',length:'',weight:''};
 const range=g(new RegExp(P_DATE+String.raw`\s*(?:to|through|thru|-|until)\s*`+P_DATE,'i'));
 if(range){r.valid_from=range[0];r.valid_to=range[1]}
 const two=(a,b)=>{const x=g(new RegExp(a+String.raw`[:\s_]*`+P_DATE,'i')),y=g(new RegExp(b+String.raw`[:\s_]*`+P_DATE,'i'));if(x&&y){r.valid_from=x[0];r.valid_to=y[0]}};
 r.width=lab(/Overall Width:/)||lab(/Max\.? Width:/)||lab(/\bWidth:/);
 r.height=lab(/Overall Height:/)||lab(/Max\.? Height:/)||lab(/\bHeight:/);
 r.length=lab(/Overall Length:/)||lab(/Max\.? Length:/)||lab(/(?<!(?:PU|Load|Unit|Trailer|Trlr\.)\s)\bLength:/);
 r.weight=num(/(?:Total )?Gross (?:Vehicle )?(?:Weight|Wt)[^:\n]*:\s*([\d,]{4,}(?:\s*lbs?\.?)?|LEGAL)/i)||num(/\bGVW:\s*([\d,]{4,})/i);
 switch(code){
  case 'AR':r.permit_no=(g(/Permit ID\s*(\d+)/i)||[''])[0];break;
  case 'CT':r.permit_no=(g(/Permit Number:\s*(\d+)/i)||[''])[0];r.weight=num(/Max Permitted Weight:\s*([\d,]+)/i)||r.weight;break;
  case 'GA':r.permit_no=(g(/PERMIT #\s*([A-Z0-9]+)/)||[''])[0];break;
  case 'IL':r.permit_no=(g(/Permit:\s*(R\d+)/)||[''])[0];break;
  case 'IN':r.permit_no=(g(/Permit #\s*(\d{3} \d{4} \d{3})/)||[''])[0];two('Effective From','Until');break;
  case 'MA':{r.permit_no=(g(/Permit Number:\s*(\w+)/)||[''])[0];two('Effective Date','Expiration Date');
   const d=grid([/^Overall Length:/,/^Overall Width:/,/^Overall Height:/],[-1,1]);if(d)[r.length,r.width,r.height]=d.idx.map(k=>clean(d.v[k]));
   for(let i=1;i<L.length;i++)if(/^\s*Permitted Weight:/.test(L[i])){const m=L[i-1].match(/^\s*([\d,]{4,})/);if(m)r.weight=m[1]}
   break}
  case 'MO':r.permit_no=(g(/Single Trip #\s*(\d+)/i)||g(/Permit #\s*(\d+)/)||[''])[0];break;
  case 'NC':r.permit_no=(g(/Permit #\s*(S\w+)/)||[''])[0];break;
  case 'NH':r.permit_no=(g(/Permit #:\s*(\d+)/)||[''])[0];two('Effective Date','Expiration Date');break;
  case 'OH':{r.permit_no=(g(/Permit Number:\s*(OH\d+)/)||[''])[0];
   const o=L.find(l=>/^\s*Overall\s{3,}/.test(l));if(o){const c=cols(o);r.length=clean(c[1]);r.width=clean(c[2]);r.height=clean(c[3])}break}
  case 'PA':{r.permit_no=(g(/Permit # :\s*([\d-]+)/)||[''])[0];
   const m=t.match(/Total:\s+(\d+)\s+(\d+)\s+Total:\s+(\d+)\s+(\d+)\s+Total:\s+(\d+)\s+(\d+)/);
   if(m){const f=(a,b)=>`${+a}' ${+b}"`;r.length=f(m[1],m[2]);r.width=f(m[3],m[4]);r.height=f(m[5],m[6])}break}
  case 'SC':r.permit_no=(g(/PERMIT #:\s*(\w+)/)||[''])[0];two('Valid From','To');break;
  case 'TX':{r.permit_no=(g(/Permit Number:\s*(\d+)/)||[''])[0];two('Effective','Expiration');
   const d=grid([/^Max\.? Width:/,/^Max Height:/,/^Max\.? Length:/],[-1,1]);if(d)[r.width,r.height,r.length]=d.idx.map(k=>clean(d.v[k]));
   for(let i=1;i<L.length;i++)if(/Load Description:\s+Gross Weight:/.test(L[i])){const m=L[i-1].match(/([\d,]{4,}|LEGAL)\s*$/);if(m)r.weight=m[1]}
   break}
  case 'CA':{r.permit_no=(g(/\b([a-z]\d{2}-\d{5,})\b/i)||[''])[0];two('\\bFROM:','\\bTO:');
   const m=t.match(/MAXIMUM HEIGHT:\s*(\S+\s*\S*")\s+MAXIMUM WIDTH:\s*(\S+\s*\S*")\s+MAXIMUM OVERALL LENGTH:\s*(\S+\s*\S*")/i);if(m){r.height=m[1];r.width=m[2];r.length=m[3]}
   r.weight=num(/GROSS NOT TO EXCEED\s*([\d,]{4,})/i)||r.weight;break}
  case 'IA':r.permit_no=(g(/Permit #\s*(\d+)/)||[''])[0];break;
  case 'MI':{r.permit_no=(g(/Permit No:\s*(\d+)/)||[''])[0];
   const e=t.match(/Effective Dates:\s*([\d\/,\s]+)/);if(e){const d=e[1].match(/\d{1,2}\/\d{1,2}\/\d{4}/g)||[];if(d.length){r.valid_from=d[0];r.valid_to=d[d.length-1]}}
   const o=L.find(l=>/^\s*Overall:\s{3,}/.test(l));if(o){const c=cols(o);r.width=clean(c[1]);r.height=clean(c[2]);r.length=clean(c[3]);r.weight=clean(c[4]||'')}break}
  case 'NE':{const i=L.findIndex(l=>/^\s*Permit No\.\s*$/.test(l));r.permit_no=i>0?((L[i-1].match(/(\d{6,})/)||[])[1]||''):(g(/Permit No\.\s*(\d+)/)||[''])[0];
   const k=L.findIndex(l=>/^\s*Valid Dates of Permits:/.test(l));const m=k>0&&L[k-1].match(new RegExp(P_DATE+String.raw`\s*-\s*`+P_DATE));if(m){r.valid_from=m[1];r.valid_to=m[2]}break}
  case 'NV':r.permit_no=(g(/Permit #:\s*(\d+)/)||[''])[0];two('Effective Date','until');break;
  case 'UT':{r.permit_no=(g(/\bNo\.\s*(\d{6,})/)||[''])[0];two('Starts','Expires');
   const i=L.findIndex(l=>/^\s*SIZE:.*Width\s+Length\s+Height/.test(l));if(i>=0){const v=cols(L[i+1]||'');if(v.length>=3){[r.width,r.length,r.height]=v.slice(-3).map(clean)}}
   r.weight=num(/Gross (?:Vehicle )?Weight:\s*([\d,]{4,})/i)||'';break}
  case 'WY':{const i=L.findIndex(l=>/Permit Number:\s*$/.test(l));r.permit_no=i>0?((L[i-1].match(/(\d{9,})/)||[])[1]||''):(g(/Permit Number:\s*(\d+)/)||[''])[0];
   two('Effective Date','Expiration Date');r.weight=num(/GVW:\s*([\d,]{4,}|LEGAL)/i)||r.weight;break}
  case 'OR':{r.permit_no=(g(/Permit #:\s*(OR[\d-]+)/)||[''])[0];two('Effective Date','until');
   const h=L.find(l=>/^\s*Height:.*Width:/.test(l));if(h){const v=h.match(new RegExp(P_VAL,'g'))||[];if(v.length>=5){r.height=clean(v[0]);r.width=clean(v[1]);r.length=clean(v[3])}}
   r.weight=num(/GVW:\s*([\d,]{4,})/i)||'';break}
  case 'WI':r.permit_no=(g(/Permit #\s*(SS\d+)/)||[''])[0];break;
  case 'WV':{r.permit_no=(g(/Permit\s*#?:\s*(\d\d-\d{5,})/)||[''])[0];
   for(let i=0;i<L.length;i++)if(/^\s*Start Date:\s+End Date:/.test(L[i])){const m=(L[i+1]||'').match(new RegExp(P_DATE+String.raw`\s+`+P_DATE));if(m){r.valid_from=m[1];r.valid_to=m[2]}}
   const d=grid([/^Height:/,/^Width:/,/^Length:/],[1,2,3]);if(d){[r.height,r.width,r.length]=d.idx.map(k=>clean(d.v[k]));const w=d.v.filter(x=>/lb/i.test(x));if(w.length)r.weight=w[w.length-1].replace(/\s*lb.*$/i,'')}
   break}
 }
 if(!r.permit_no)r.permit_no=(g(/Permit\s*(?:Number|#|No\.?|ID)[:\s#]*([A-Z0-9-]{6,})/i)||g(/No\.\s*(\d{6,})/)||[''])[0];
 if(!r.valid_to)r.valid_to=(g(/(?:Expires?|Expiration|To|until)[:\s]*(\d{1,2}\/\d{1,2}\/\d{4})/i)||[''])[0];
 for(const k of ['width','height','length'])r[k]=clean(r[k]).replace(/^(\d+)-(\d\d)$/,(_,a,b)=>`${+a}' ${+b}"`).replace(/(\d+)\s*ft\s*(\d+)\s*in/i,`$1' $2"`).replace(/'(\d)/,"' $1");
 r.weight=String(r.weight||'').replace(/\s+/g,' ').trim();
 const ps=parseSteps(t,L,code);r.steps=ps.steps;r.mode=ps.mode;if(ps.total)r.total_miles=ps.total;
 return r;
}
function parseSteps(t,L=t.split('\n'),code=''){
 const steps=[];let total=0;
 const roadOf=s=>{const m=String(s).match(/\b(I|US|SR|IL|IN|NC|SC|GA|NH|MA|CT|OH|PA|TX|WI|WV|MO|AR|[A-Z]{2})[- ]?\d+[A-Z]?(?:\s+(?:N|S|E|W|NB|SB|EB|WB|BUS|ALT))?\b/);return m?m[0]:''};
 // ProMiles routing table: Miles | Route | To | Distance (OH, IN, GA, MA, WV, TX, OR, CO, NM)
 const re=/^\s*(<\s*0\.1|\d+\.\d+)\s{2,}(\S.*?)\s{2,}(\S.*?)\s{2,}(\d+\.\d+)(?:\s+\d{1,2}:\d\d(?::\d\d)?)?\s*$/;
 // the same table with Route first: Route | Miles | To | Distance (NH)
 const re2=/^\s*([A-Za-z].*?)\s{2,}(\d+\.\d+)\s{2,}(\S.*?)\s{2,}(\d+\.\d+)(?:\s+\d{1,2}:\d\d(?::\d\d)?)?\s*$/;
 for(const l of L){let m=l.match(re);
  if(m&&!/^(Origin|Destination)\b/i.test(m[2])){steps.push({road:m[2].replace(/\s+(se|sw|ne|nw|n|s|e|w)$/i,''),text:m[3],cum:parseFloat(m[4])});continue}
  m=l.match(re2);if(m&&!/^(Origin|Destination|Final)/i.test(m[1]))steps.push({road:m[1].replace(/\s+(se|sw|ne|nw|n|s|e|w)$/i,''),text:m[3],cum:parseFloat(m[4])});}
 if(steps.length)return {steps,total:steps[steps.length-1].cum,mode:'before'};
 // numbered directions with leg miles: "2. [state] Go on I-57 (163.1 miles)" (IL), "3. Keep left at the fork onto I-85 N (34.61 mi)" (NC)
 let cum=0;
 for(const l of L){const c=l.match(/^\s*[^\d\s].*\((\d+(?:\.\d+)?)\s*mi(?:les)?\)\s*$/);if(c&&steps.length&&!/^\s*\d{1,3}\.\s/.test(l)){cum+=parseFloat(c[1]);continue}
  const m=l.match(/^\s*(\d{1,3})\.\s+(?:\[[^\]]*\]\s*)?(.+?)\s*(?:\((\d+(?:\.\d+)?)\s*mi(?:les)?\))?\s*$/);
  if(!m||/^\d+\.\s+(Motor Carrier|Owner|NHDOT|Maximum|Pre-Trip|Did you)/i.test(l.trim()))continue;
  const n=+m[1];if(n!==steps.length+1)continue;
  let text=m[2].replace(/^Border Start:\s*(.+?)\s*-\s*(\S+)$/i,'Start at the $1 state line on $2').replace(/^Border End:\s*(.+?)\s*-\s*(\S+)$/i,'End at the $1 state line on $2');
  steps.push({road:roadOf(text),text,cum:+cum.toFixed(2)});if(m[3])cum+=parseFloat(m[3]);}
 const legs=L.filter(l=>/^\s*.*\(\d+(?:\.\d+)?\s*mi(?:les)?\)\s*$/.test(l)).length;
 if(steps.length>1&&legs>=steps.length/2){const tt=t.match(/Total (?:trip )?distance:\s*(\d+(?:\.\d+)?)/i);total=tt?+tt[1]:+cum.toFixed(2);return {steps,total,mode:'after'}}
 steps.length=0;
 // SC: Origin [lat,lon] / Instruction | Miles / Destination [lat,lon]
 const o=t.match(/Origin:\s*(.+?)\s*\[(-?\d+\.\d+),\s*(-?\d+\.\d+)\]/),d=t.match(/Destination:\s*(.+?)\s*\[(-?\d+\.\d+),\s*(-?\d+\.\d+)\]/);
 if(o&&d){cum=0;steps.push({road:roadOf(o[1]),text:'Start at '+o[1],cum:0,lat:+o[2],lon:+o[3]});
  const i0=L.findIndex(l=>/^\s*Instruction\s{2,}Miles/.test(l));
  for(let i=i0+1;i0>=0&&i<L.length&&!/^\s*Destination:/.test(L[i]);i++){const m=L[i].match(/^\s*(.+?)\s{2,}(\d+(?:\.\d+)?)\s*$/);if(!m)continue;
   if(steps.length>1||!/^Start on/i.test(m[1]))steps.push({road:roadOf(m[1]),text:m[1].replace(/\s+([NSEW])\s+\1$/,' $1'),cum:+cum.toFixed(2)});cum+=parseFloat(m[2])}
  steps.push({road:roadOf(d[1]),text:'Arrive at '+d[1],cum:+cum.toFixed(2),lat:+d[2],lon:+d[3]});return {steps,total:+cum.toFixed(2),mode:'after'}}
 return lineSteps(t,code);
}

// Route written as a text line (AR, MO, WI, IA, MI "START ON ..., END ON ...", NE mileposts, CT "84 WEST- 91 SOUTH-", UT, CA, PA Leg table).
// Same rules as the Telegram bot's routeLineSteps; has(id) is an optional check against a state road map.
const ST_NAMES={AL:'Alabama',AK:'Alaska',AZ:'Arizona',AR:'Arkansas',CA:'California',CO:'Colorado',CT:'Connecticut',DE:'Delaware',DC:'District of Columbia',FL:'Florida',GA:'Georgia',HI:'Hawaii',ID:'Idaho',IL:'Illinois',IN:'Indiana',IA:'Iowa',KS:'Kansas',KY:'Kentucky',LA:'Louisiana',ME:'Maine',MD:'Maryland',MA:'Massachusetts',MI:'Michigan',MN:'Minnesota',MS:'Mississippi',MO:'Missouri',MT:'Montana',NE:'Nebraska',NV:'Nevada',NH:'New Hampshire',NJ:'New Jersey',NM:'New Mexico',NY:'New York',NC:'North Carolina',ND:'North Dakota',OH:'Ohio',OK:'Oklahoma',OR:'Oregon',PA:'Pennsylvania',RI:'Rhode Island',SC:'South Carolina',SD:'South Dakota',TN:'Tennessee',TX:'Texas',UT:'Utah',VT:'Vermont',VA:'Virginia',WA:'Washington',WV:'West Virginia',WI:'Wisconsin',WY:'Wyoming'};
const NOT_ROADS=new Set('NO IN AT TO OF MP MM MI FT AM PM BY ON OR EB WB NB SB LN RD ST DR HW CO'.split(' '));
const ST_PREFIX=new Set((Object.keys(ST_NAMES).join(' ')+' SR SH SL SS FM RM LP').split(' '));
function roadIds(text,code=''){const out=[];
 const s=String(text||'').toUpperCase().replace(/\u2212/g,'-').replace(/INTERSTATE\s+/g,'I-').replace(/U\.S\.\s*/g,'US-').replace(/STATE (?:ROUTE|HIGHWAY|RD)\s+/g,'SR-');
 const re=/\b(IH|I|US|CR|[A-Z]{2})[- ]?0*(\d{1,4})([A-Z]?)(?=\b|[NSEW]{1,2}FR\b|FR\b)/g;let m;
 while((m=re.exec(s))){const p=m[1];if(NOT_ROADS.has(p)&&p!==code)continue;
  const cls=p==='I'||p==='IH'?'I':p==='US'?'US':p==='CR'?'C':ST_PREFIX.has(p)?'S':'';if(!cls)continue;
  const id=cls+m[2];if(!out.includes(id))out.push(id)}
 return out}
function neighborOf(text,own){const t=String(text||'');const names=Object.entries(ST_NAMES).sort((a,b)=>b[1].length-a[1].length);
 const byName=s=>{const e=names.find(([,n])=>s.toLowerCase().startsWith(n.toLowerCase()));return e?e[0]:''};
 let m=t.match(/BORDER OF\s+([A-Z][A-Za-z ]+?)(?:\)|,|$|\s+AT\b)/i);if(m){const c=byName(m[1].trim());if(c&&c!==own)return c}
 for(const [c,n] of names)if(c!==own&&new RegExp('\\b'+n+'\\s+(?:state\\s+)?line','i').test(t))return c;
 m=t.match(/\b([A-Z]{2})(?:\/([A-Z]{2}))?\s+(?:State\s+)?Line\b/);if(m){const c=[m[1],m[2]].find(x=>x&&x!==own&&ST_NAMES[x]);if(c)return c}
 return ''}
// Interstates and US routes among bare numbers (CT "84 WEST- 91 SOUTH-", PA SR numbers); without a road map these decide I- vs state route
const BARE_I={CT:[84,91,95,291,384,395,691],PA:[70,76,78,79,80,81,83,84,86,90,95,99,176,180,276,279,283,376,476,579]},BARE_US={CT:[1,5,6,7,44,202],PA:[1,6,11,15,19,22,30,40,62,119,202,206,209,219,220,222,322,422,522]};
function lineSteps(t0,code,has){
 const t=t0.replace(/\u2212/g,'-'),BORDER=/state\s*line|border|\bline\b/i;
 const bare=n=>{n=+n;if(has)return ['I','US','S'].map(c=>c+n).find(has)||'';return (BARE_I[code]||[]).includes(n)?'I'+n:(BARE_US[code]||[]).includes(n)?'US'+n:'S'+n};
 const nameOf=id=>id.startsWith('I')?'I-'+id.slice(1):id.startsWith('US')?'US-'+id.slice(2):code+'-'+id.slice(1);
 const done=steps=>({steps,total:0,mode:'after'});
 // NE: "Detailed Routing: START I-80 W MP DOUGLAS 455.31;END I-80 MP KIMBALL 0.00" (mileposts give the miles; MP 0 is the state line)
 const det=t.match(/Detailed Routing:\s+(.+)/);
 if(det&&/\bMP\b/.test(det[1])){const steps=[];let cum=0,prev=null;
  for(const part of det[1].split(';')){const mp=part.match(/\bMP\s+.*?(\d+(?:\.\d+)?)\s*$/),id=roadIds(part.replace(/\bMP\b.*$/,''),code)[0];if(!id)continue;
   const v=mp?parseFloat(mp[1]):null;
   if(prev&&cum!=null)cum=prev.id===id&&v!=null&&prev.v!=null?+(cum+Math.abs(v-prev.v)).toFixed(2):null;
   const name=part.replace(/^\s*(START|END)\s+/i,'').replace(/\s+MP\b.*$/,'').trim(),end=/^\s*END\b/i.test(part),start=!steps.length;
   steps.push({road:name,text:(start?'Start on ':end?'End on ':'Take ')+name+(v===0?' at the state line':''),...(cum!=null?{cum}:{}),border:v===0,start,end});prev={id,v}}
  if(steps.length>1){const last=steps[steps.length-1];return {steps,total:last.cum||0,mode:'after'}}}
 // "START ON ..., ..., END ON ..." (AR, MO, WI, IA, MI); label lines such as "Authorized Route:" may sit inside it
 let m=null;{const i=t.search(/START ON\s/);
  if(i>=0){const lines=t.slice(i).split('\n'),take=[];let ended=false;
   for(const l of lines){if(/^\s*[A-Za-z ]{3,30}:\s*$/.test(l))continue;
    if(ended){const j=take.join(' '),open=(j.match(/\(/g)||[]).length-(j.match(/\)/g)||[]).length;if((open>0||/BORDER|STATE LINE|\bLINE\b/i.test(l))&&take.length<12)take.push(l);else break;continue}
    take.push(l);if(/END ON/.test(l))ended=true;if(take.length>12)break}
   if(ended)m=take.join('\n')}}
 if(m){const s=m.replace(/\s*\n\s*/g,' ').replace(/^.*?(START ON)/,'$1');const parts=[];let depth=0,cur='';
  for(const ch of s){if(ch==='(')depth++;if(ch===')')depth--;if(ch===','&&depth<=0){parts.push(cur);cur=''}else cur+=ch}parts.push(cur);
  const steps=[];let last='';
  parts.forEach((p,i)=>{const txt=p.trim(),id=roadIds(txt.replace(/^(START|END) ON\s+/i,''),code)[0],first=i===0,end=/^END ON/i.test(txt);if(!id)return;
   const name=txt.replace(/^(START|END) ON\s+/i,'').replace(/\(.*$/,'').replace(/\s+AT\s+.*$/i,'').trim(),nb=neighborOf(txt,code),b=BORDER.test(txt);
   if(first)steps.push({road:name,text:'Start on '+name+(b?' at the state line':''),border:b,start:true,nb});
   else if(end)steps.push({road:name,text:'End on '+name+(b?' at the state line':''),border:b,end:true,nb});
   else if(id!==last){const where=(txt.match(/\((IN [^)]*)\)/i)||[])[1];steps.push({road:name,text:'Take '+name+(where?' ('+where.toLowerCase()+')':'')})}
   last=id});
  if(steps.length>1)return done(steps)}
 // CT: "Authorized Routes: 84 WEST- 5/15 CHARTER OAK BRIDGE- 91 SOUTH- ..."
 m=t.match(/Authorized Routes:\s+([\s\S]+?)\n\s*(?:RESTRICTIONS|[A-Z][A-Z ]{8,}\n)/);
 if(m){const o=(t.match(/Trip Origin:\s+(.+)/)||[])[1]||'',d=(t.match(/Trip Destination:\s+(.+)/)||[])[1]||'';
  const parts=m[1].replace(/\s*\n\s*/g,' ').split(/-\s+|-$/).map(x=>x.trim()).filter(Boolean);const steps=[];let last='';
  parts.forEach((p,i)=>{const n=p.match(/^(\d{1,4})(?:\/\d+)?\s*(.*)$/),id=n?bare(n[1]):roadIds(p,code)[0];if(!id||id===last)return;
   const name=nameOf(id)+(n&&n[2]?' '+n[2]:'');
   steps.push(i===0?{road:name,text:'Start on '+name+(BORDER.test(o)?' at the '+o.trim():''),border:BORDER.test(o),start:true,nb:neighborOf(o,code)}:{road:name,text:'Take '+name});last=id});
  if(steps.length>1){const lr=steps[steps.length-1].road;steps.push({road:lr,text:'End on '+lr+(BORDER.test(d)?' at the '+d.trim():''),border:BORDER.test(d),end:true,nb:neighborOf(d,code)});return done(steps)}}
 // UT: "ROUTING:\nI-80W, US-201W, I-80W US-179S"; CA: "AUTHORIZED HIGHWAYS ...\n* from X - 080E - to NV LINE 80 exit *"
 const list=(t.match(/ROUTING:\s*\n(.+)/)||[])[1]||'',ca=(t.match(/AUTHORIZED HIGHWAYS[^\n]*\n(.+)/)||[])[1]||'';const ids=[];
 if(list)for(const x of list.matchAll(/\b(?:I|US|SR|[A-Z]{2})-?\d{1,4}[NSEW]?\b/g)){const id=roadIds(x[0].replace(/[NSEW]$/,''),code)[0];if(id)ids.push([id,x[0]])}
 if(ca)for(const x of ca.matchAll(/-\s*0*(\d{1,3})([NSEW])\s*-/g)){const id=has?bare(x[1]):'I'+(+x[1]);if(id)ids.push([id,nameOf(id)+' '+x[2]])}
 // UT: "LOAD: ...   From: <address>   To: <address>" in two columns; an end outside the state is a state line
 let uf='',ut='';{const b=t.match(/^[^\n]*From:\s*([\s\S]*?)\n[^\n]*\bMiles:/m);if(b&&code==='UT'){const ls=b[0].split('\n');ls.pop();
   ls.forEach((l,i)=>{if(i===0){const m=l.match(/From:\s*(.*?)\s{3,}To:\s*(.*)$/);if(m){uf+=m[1]+' ';ut+=m[2]+' '}}else{const c=l.trim().split(/\s{3,}/);uf+=(c[0]||'')+' ';ut+=(c[1]||'')+' '}})}}
 const stOf=s=>(s.match(/,\s*([A-Z]{2})\b(?=\s*(?:\d{5}|,|$))/)||[])[1]||'';
 const miles=+((t.match(/\b[A-Z][a-z]+ Miles:\s*(\d+(?:\.\d+)?)/)||[])[1]||0);
 if(ids.length){const o=(t.match(/ORIGIN:\s*(.+?)(?:\s{3,}|$)/m)||[])[1]||(stOf(uf)&&stOf(uf)!==code?'state line':''),d=(t.match(/DESTINATION:\s*(.+)/)||[])[1]||(stOf(ut)&&stOf(ut)!==code?'state line':'');const steps=[];let last='';
  for(const [id,name] of ids){if(id===last)continue;steps.push({road:name,text:(steps.length?'Take ':'Start on ')+name});last=id}
  const lr=steps[steps.length-1].road;
  if(BORDER.test(o))Object.assign(steps[0],{border:true,nb:neighborOf(o,code),text:steps[0].text+' at the '+o.trim()});
  else if(o)steps[0].text+=' at '+o.trim();
  steps.push({road:lr,text:'End on '+lr+(BORDER.test(d)?' at the '+d.trim():''),border:BORDER.test(d),end:true,nb:neighborOf(d,code)});return {steps,total:miles,mode:'after'}}
 // PA: "Leg Route Dir SR Miles To Intersection County" table
 const rows=[...t.matchAll(/^\s*(\d{1,2})\s{2,}(\d{4}|CR)\s{2,}(?:([NSEW])\s{2,})?(\d+\.\d+)\s{2,}(.+?)(?:\s{2,}\S+)?\s*$/gm)];
 if(rows.length>1){const steps=[];let cum=0;const seen=new Set();
  for(const r of rows){if(seen.has(r[1]))continue;seen.add(r[1]);cum+=parseFloat(r[4]);
   const id=r[2]==='CR'?'':bare(r[2]);
   const name=r[2]==='CR'?'Ramp':nameOf(id)+(r[3]?' '+r[3]:'');
   steps.push({road:name,text:'To '+r[5].trim(),cum:+cum.toFixed(2)})}
  const org=(t.match(/Origin[\s\S]{0,400}/)||[''])[0];
  if(/STATE LINE|BORDER/i.test(org)&&steps.length)steps.unshift({road:steps[0].road,text:'Start on '+steps[0].road+' at the state line',cum:0,border:true,start:true});
  return {steps,total:+cum.toFixed(2),mode:'before'}}
 return {steps:[],total:0,mode:'after'}}
if(typeof module!=='undefined')module.exports={parsePermit};
