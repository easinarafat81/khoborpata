// Static admin পাতা (prototype v3 admin অংশের কাঠামো অনুযায়ী)।
// সম্পূর্ণ UI (audit #৩৪): source on/off, বিভাগ mapping বসানো/মোছা,
// ব্রেকিং pin বসানো/তোলা, takedown, push queue, app-update প্রকাশ/
// বন্ধ, AI সামারি toggle, সামারি regenerate (খবর/cluster/সব)।
// নিরাপত্তা (audit #৪): feed থেকে আসা কোনো মানই innerHTML-এ বসে না —
// সব লেখা DOM node-এ textContent দিয়ে বসে, তাই headline-এ
// <img onerror=...> থাকলেও admin-এর browser-এ চলবে না।
// Token শুধু এই পাতার memory-তে (variable) থাকে — sessionStorage/
// localStorage-এ নয়; পাতা reload করলেই আবার লিখতে হবে। আগের সংস্করণ
// sessionStorage-এ রেখেছিল বলে পুরোনো মানটা মুছে দেওয়া হয়।
export const ADMIN_HTML = `<!doctype html>
<html lang="bn"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>খবরপাতা Admin</title>
<style>
body{font-family:system-ui,sans-serif;background:#f4f5f7;color:#14181f;margin:0;padding:20px}
.wrap{max-width:980px;margin:auto}.grid{display:grid;grid-template-columns:1fr 1fr;gap:16px}
@media(max-width:720px){.grid{grid-template-columns:1fr}}
.box{background:#fff;border:1px solid #e5e8ee;border-radius:16px;padding:16px}
.row{display:flex;align-items:center;gap:10px;padding:9px 0;border-top:1px solid #eef1f6;font-size:13.5px}
.grow{flex:1;line-height:1.45}.muted{color:#6b7280;font-size:12.5px}
button{background:#0a3c75;color:#fff;border:0;border-radius:9px;padding:8px 14px;cursor:pointer}
button.danger{background:#d92d20}button.ghost{background:#eef1f6;color:#14181f}
input,select,textarea{border:1px solid #d7dce5;border-radius:9px;padding:8px;font:inherit;font-size:13.5px}
textarea{width:100%;min-height:60px;box-sizing:border-box}
#log{white-space:pre-wrap;background:#14181f;color:#d1fae5;border-radius:12px;padding:12px;font-size:12.5px;min-height:40px}
</style></head><body><div class="wrap">
<h1>🛠 খবরপাতা Admin</h1>
<p class="muted">প্রতিটি বদলে config version বাড়বে; ফোন পরের sync-এ নতুন config পাবে। Takedown/source বন্ধ সার্ভার থেকে সঙ্গে সঙ্গে কার্যকর।</p>
<div class="box" style="margin-bottom:16px">
  <div class="row" style="border:0"><div class="grow"><b>Admin token</b><br><span class="muted">Server-এর ADMIN_TOKEN secret; শুধু এই পাতার memory-তে থাকে, reload করলে আবার লিখতে হবে</span></div>
  <input id="token" type="password" placeholder="token" autocomplete="off">
  <button id="load">লোড করো</button></div>
  <div class="muted" id="version"></div>
</div>
<div class="grid">
  <div class="box"><h3>Source on/off ও health</h3><div id="sources"></div></div>
  <div class="box"><h3>বিভাগ mapping</h3>
    <div class="row"><input id="mapRaw" class="grow" placeholder="কাঁচা বিভাগ (যেমন: sports)"><select id="mapCat"></select>
    <button id="mapSave">বসাও</button></div><div id="mappings"></div></div>
  <div class="box"><h3>ব্রেকিং pin ও takedown</h3><div id="breaking"></div><div id="stories"></div></div>
  <div class="box"><h3>Push পাঠানো (FCM পরে — এখন queue/log)</h3>
    <textarea id="pushText" placeholder="Push-এর লেখা…"></textarea>
    <div class="row"><div class="grow">কাদের কাছে</div>
    <select id="pushTarget"><option value="all">সবাই (ব্রেকিং)</option><option value="district">জেলা follow করা</option><option value="national">জাতীয় follow করা</option></select>
    <button id="pushSend">Queue করো</button></div><div id="pushLog" class="muted"></div></div>
  <div class="box"><h3>App update প্রকাশ</h3>
    <div class="muted" id="updateNow"></div>
    <div class="row"><span class="grow">versionCode</span><input id="updCode" type="number" min="1" style="width:110px"></div>
    <div class="row"><span class="grow">versionName</span><input id="updName" placeholder="1.4.0" style="width:110px"></div>
    <div class="row"><span class="grow">APK URL (https)</span><input id="updUrl" class="grow" placeholder="https://…/khoborpata.apk"></div>
    <div class="row"><span class="grow">Notes</span><input id="updNotes" class="grow" placeholder="কী নতুন"></div>
    <div class="row"><label class="grow"><input id="updMandatory" type="checkbox"> Mandatory (জোর করে update)</label>
    <button id="updatePublish">প্রকাশ করো</button>
    <button id="updateClear" class="danger">Update বন্ধ</button></div>
    <div class="muted">APK URL খালি রাখলে update prompt যাবে না। Mandatory শুধু জরুরি বদলে — ভুল manifest-এ অ্যাপ আটকে যেতে পারে।</div></div>
  <div class="box"><h3>AI সামারি ও regenerate</h3>
    <div class="row"><div class="grow" id="aiState">AI toggle অবস্থা লোড হয়নি</div>
    <button id="aiToggle">বদলাও</button></div>
    <div class="row"><div class="grow">সব খবরের সামারি আবার তৈরি (সাম্প্রতিক ৩০০টি)</div>
    <button id="summaryAll" class="ghost">সব regenerate</button></div>
    <div class="muted">AI ON থাকলেও binding না থাকলে/ quota শেষ হলে extractive fallback। একক খবর/cluster-এর regenerate নিচের তালিকায়।</div>
    <h3>Cluster সামারি</h3><div id="clusters"></div></div>
</div>
<h3>Log</h3><div id="log"></div>
</div>
<script>
const $=id=>document.getElementById(id);
const log=m=>{$("log").textContent=new Date().toLocaleTimeString()+" "+m+"\\n"+$("log").textContent};
// Token শুধু memory-তে; পুরোনো সংস্করণের sessionStorage মান মুছে ফেলা হয়
try{sessionStorage.removeItem("kp_admin_token")}catch(e){}
let adminToken="";
function el(tag,className,text){
  const n=document.createElement(tag);
  if(className)n.className=className;
  if(text!=null)n.textContent=String(text);
  return n;
}
function row(mainText,mutedText,buttons){
  const r=el("div","row"),grow=el("div","grow");
  grow.append(el("span",null,mainText));
  if(mutedText!=null){grow.append(el("br"),el("span","muted",mutedText));}
  r.append(grow);
  for(const b of buttons||[])r.append(b);
  return r;
}
function btn(label,className,dataset){
  const b=el("button",className,label);
  for(const[k,v]of Object.entries(dataset||{}))b.dataset[k]=String(v);
  return b;
}
async function api(path,opts={}){
  const typed=$("token").value.trim();
  if(typed){adminToken=typed;$("token").value="";}
  const r=await fetch(path,{...opts,headers:{"content-type":"application/json","authorization":"Bearer "+adminToken}});
  const data=await r.json().catch(()=>({}));
  if(!r.ok)throw new Error(r.status+" "+(data.error||""));
  return data;
}
let state=null;
async function load(){
  state=await api("/api/admin/state");
  $("version").textContent="Config version: v"+state.configVersion;
  const healthLabel=h=>{
    if(!h)return"health তথ্য নেই";
    const labels={ok:"✓ চলছে",error:"✗ ব্যর্থ",empty:"○ ০ খবর",stale:"◐ বাসি (৪ ঘণ্টা+ সফল নয়)",
      disabled:"■ বন্ধ করা", "url-todo":"■ URL যাচাই বাকি", "never-run":"○ এখনো চলেনি"};
    return (labels[h.status]||h.status)+
      (h.lastSuccessAt?" · শেষ সফল "+h.lastSuccessAt:"")+
      " · শেষবার "+h.itemCount+" খবর"+(h.error?" · "+h.error:"");
  };
  $("sources").replaceChildren(...state.sources.map(s=>row(
    s.name+" · "+s.type+" · এখন "+(s.storyCount||0)+" খবর",
    healthLabel(s.health)+(s.url?"":" · URL TODO"),
    [btn(s.enabled?"বন্ধ করো":"চালু করো",s.enabled?"danger":"",{src:s.id,on:!s.enabled})])));
  $("mapCat").replaceChildren(...state.categories.map(c=>{
    const o=el("option",null,c.name);o.value=c.id;return o;
  }));
  const mappings=Object.entries(state.categoryMappings||{});
  $("mappings").replaceChildren(...(mappings.length?mappings.map(([k,v])=>row(k,v,
    [btn("মোছো","danger",{mapDelete:k})])):[el("p","muted","কোনো mapping নেই")]));
  $("breaking").replaceChildren(...(state.breakingPinId
    ?[row("📌 ব্রেকিং pin চালু আছে",state.breakingPinId,
        [btn("Pin তুলে নাও","danger",{pinClear:"1"})])]
    :[el("p","muted","ব্রেকিং pin নেই — স্বয়ংক্রিয় ব্রেকিং চলছে")]));
  $("stories").replaceChildren(...state.recentStories.map(s=>row(
    s.title,
    s.sourceName+" · "+(s.publishedAt||"")+(s.takenDown?" · সরানো":"")+(state.breakingPinId===s.id?" · 📌 ব্রেকিং":""),
    [btn("Pin","ghost",{pin:s.id}),
     btn("সামারি","ghost",{summaryStory:s.id}),
     btn(s.takenDown?"ফেরাও":"সরাও","danger",{takedown:s.id,on:!s.takenDown})])));
  $("pushLog").replaceChildren(...(state.pushQueue||[]).slice(-5)
    .map(p=>el("div",null,"• "+p.title+" → "+p.target+" ("+p.status+")")));
  $("aiState").textContent="Workers AI সামারি: "+(state.aiSummary?"ON":"OFF")+
    (state.aiBindingPresent?" · AI binding আছে":" · AI binding নেই (extractive চলবে)");
  $("aiToggle").textContent=state.aiSummary?"AI বন্ধ করো":"AI চালু করো";
  const u=state.appUpdate||{};
  $("updateNow").textContent="এখনকার manifest: v"+(u.versionName||"?")+" (code "+(u.versionCode||"?")+")"+
    (u.apkUrl?" · "+u.apkUrl:" · APK URL নেই (update prompt যাবে না)")+
    (u.mandatory?" · MANDATORY":"");
  if(document.activeElement.id!=="updCode")$("updCode").value=u.versionCode||"";
  if(document.activeElement.id!=="updName")$("updName").value=u.versionName||"";
  if(document.activeElement.id!=="updUrl")$("updUrl").value=u.apkUrl||"";
  if(document.activeElement.id!=="updNotes")$("updNotes").value=u.notes||"";
  $("updMandatory").checked=!!u.mandatory;
  const clusters=state.clusters||[];
  $("clusters").replaceChildren(...(clusters.length?clusters.map(c=>row(
    c.title,
    c.sourceCount+" পত্রিকা · "+c.storyCount+" খবর · "+(c.latestAt||""),
    [btn("সামারি","ghost",{summaryCluster:c.id})]))
    :[el("p","muted","কোনো cluster নেই")]));
  log("state লোড হয়েছে, config v"+state.configVersion);
}
document.addEventListener("click",async e=>{
  const b=e.target.closest("button");if(!b)return;
  try{
    if(b.id==="load")await load();
    else if(b.dataset.src){const r=await api("/api/admin/sources/"+encodeURIComponent(b.dataset.src),{method:"POST",body:JSON.stringify({enabled:b.dataset.on==="true"})});log("source বদল, config v"+r.configVersion);await load();}
    else if(b.dataset.pin){const r=await api("/api/admin/breaking",{method:"POST",body:JSON.stringify({storyId:b.dataset.pin})});log("ব্রেকিং pin, config v"+r.configVersion);await load();}
    else if(b.dataset.pinClear){const r=await api("/api/admin/breaking",{method:"DELETE"});log("ব্রেকিং pin তোলা হয়েছে, config v"+r.configVersion);await load();}
    else if(b.dataset.takedown){const r=await api("/api/admin/takedown",{method:"POST",body:JSON.stringify({storyId:b.dataset.takedown,takenDown:b.dataset.on==="true"})});log("takedown বদল, config v"+r.configVersion);await load();}
    else if(b.dataset.mapDelete){if(!confirm("Mapping মোছা হবে: "+b.dataset.mapDelete))return;const r=await api("/api/admin/category-mapping",{method:"DELETE",body:JSON.stringify({raw:b.dataset.mapDelete})});log("mapping মোছা হয়েছে, "+r.storiesRecategorized+" খবর আবার বিভাগ পেয়েছে, config v"+r.configVersion);await load();}
    else if(b.dataset.summaryStory){const r=await api("/api/admin/summary/regenerate",{method:"POST",body:JSON.stringify({storyId:b.dataset.summaryStory})});log("খবরের সামারি regenerate ("+r.method+"), config v"+r.configVersion);await load();}
    else if(b.dataset.summaryCluster){const r=await api("/api/admin/summary/regenerate",{method:"POST",body:JSON.stringify({clusterId:b.dataset.summaryCluster})});log("cluster সামারি regenerate ("+r.method+"), config v"+r.configVersion);await load();}
    else if(b.id==="aiToggle"){const next=!(state&&state.aiSummary);const r=await api("/api/admin/ai-summary",{method:"POST",body:JSON.stringify({enabled:next})});log("AI সামারি "+(r.aiSummary?"ON":"OFF")+(r.aiBindingPresent?"":" (binding নেই — extractive)")+", config v"+r.configVersion);await load();}
    else if(b.id==="summaryAll"){if(!confirm("সাম্প্রতিক ৩০০ খবর ও সব cluster-এর সামারি আবার তৈরি হবে। চলবে?"))return;const r=await api("/api/admin/summary/regenerate",{method:"POST",body:JSON.stringify({all:true})});log("সামারি regenerate: "+r.stories+"/"+r.totalStories+" খবর, "+r.clusters+" cluster (extractive "+r.methods.extractive+", AI "+r.methods["workers-ai"]+"), config v"+r.configVersion);await load();}
    else if(b.id==="updatePublish"){
      const payload={versionCode:parseInt($("updCode").value,10),versionName:$("updName").value.trim(),
        apkUrl:$("updUrl").value.trim()||null,notes:$("updNotes").value,mandatory:$("updMandatory").checked};
      if(payload.mandatory&&!confirm("MANDATORY update প্রকাশ হবে — সব পুরোনো অ্যাপ জোর করে update চাইবে। নিশ্চিত?"))return;
      const r=await api("/api/admin/app-update",{method:"POST",body:JSON.stringify(payload)});
      log("app-update প্রকাশ: v"+r.appUpdate.versionName+" code "+r.appUpdate.versionCode+(r.appUpdate.apkUrl?"":" (APK URL নেই)")+", config v"+r.configVersion);await load();}
    else if(b.id==="updateClear"){if(!confirm("Update prompt বন্ধ হবে (apkUrl null, mandatory off)। চলবে?"))return;const r=await api("/api/admin/app-update",{method:"POST",body:JSON.stringify({apkUrl:null,mandatory:false})});log("update বন্ধ করা হয়েছে, config v"+r.configVersion);await load();}
    else if(b.id==="mapSave"){const r=await api("/api/admin/category-mapping",{method:"POST",body:JSON.stringify({raw:$("mapRaw").value,category:$("mapCat").value})});log("mapping বসেছে, config v"+r.configVersion);await load();}
    else if(b.id==="pushSend"){const r=await api("/api/admin/push",{method:"POST",body:JSON.stringify({title:$("pushText").value,target:$("pushTarget").value})});log("push queue হয়েছে ("+r.push.status+"), config v"+r.configVersion);await load();}
  }catch(err){log("ভুল: "+err.message)}
});
</script></body></html>`;
