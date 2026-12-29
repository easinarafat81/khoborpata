// Static admin পাতা (prototype v3 admin অংশের কাঠামো অনুযায়ী)।
// Token browser-এই থাকে (sessionStorage), server-এ env secret-এর সঙ্গে মিলিয়ে যাচাই হয়।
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
  <div class="row" style="border:0"><div class="grow"><b>Admin token</b><br><span class="muted">Server-এর ADMIN_TOKEN secret; এখানে লিখলে শুধু এই tab-এ থাকে</span></div>
  <input id="token" type="password" placeholder="token" autocomplete="off">
  <button id="load">লোড করো</button></div>
  <div class="muted" id="version"></div>
</div>
<div class="grid">
  <div class="box"><h3>Source on/off ও health</h3><div id="sources"></div></div>
  <div class="box"><h3>বিভাগ mapping</h3>
    <div class="row"><input id="mapRaw" class="grow" placeholder="কাঁচা বিভাগ (যেমন: sports)"><select id="mapCat"></select>
    <button id="mapSave">বসাও</button></div><div id="mappings"></div></div>
  <div class="box"><h3>ব্রেকিং pin ও takedown</h3><div id="stories"></div></div>
  <div class="box"><h3>Push পাঠানো (FCM পরে — এখন queue/log)</h3>
    <textarea id="pushText" placeholder="Push-এর লেখা…"></textarea>
    <div class="row"><div class="grow">কাদের কাছে</div>
    <select id="pushTarget"><option value="all">সবাই (ব্রেকিং)</option><option value="district">জেলা follow করা</option><option value="national">জাতীয় follow করা</option></select>
    <button id="pushSend">Queue করো</button></div><div id="pushLog" class="muted"></div></div>
</div>
<h3>Log</h3><div id="log"></div>
</div>
<script>
const $=id=>document.getElementById(id);
const log=m=>{$("log").textContent=new Date().toLocaleTimeString()+" "+m+"\\n"+$("log").textContent};
$("token").value=sessionStorage.getItem("kp_admin_token")||"";
async function api(path,opts={}){
  const token=$("token").value.trim(); sessionStorage.setItem("kp_admin_token",token);
  const r=await fetch(path,{...opts,headers:{"content-type":"application/json","authorization":"Bearer "+token}});
  const data=await r.json().catch(()=>({}));
  if(!r.ok) throw new Error(r.status+" "+(data.error||""));
  return data;
}
let state=null;
async function load(){
  state=await api("/api/admin/state");
  $("version").textContent="Config version: v"+state.configVersion;
  $("sources").innerHTML=state.sources.map(s=>
    '<div class="row"><div class="grow"><b>'+s.name+'</b> · '+s.type+'<br><span class="muted">'+
    (s.health?(s.health.ok?"✓ শেষ সফল "+(s.health.lastSuccessAt||"")+" · "+s.health.itemCount+" খবর":"✗ "+(s.health.error||"ব্যর্থ")):"health তথ্য নেই")+
    (s.url?"":" · URL TODO")+'</span></div>'+
    '<button class="'+(s.enabled?"danger":"")+'" data-src="'+s.id+'" data-on="'+(!s.enabled)+'">'+(s.enabled?"বন্ধ করো":"চালু করো")+'</button></div>').join("");
  $("mapCat").innerHTML=state.categories.map(c=>'<option value="'+c.id+'">'+c.name+'</option>').join("");
  $("mappings").innerHTML=Object.entries(state.categoryMappings||{}).map(([k,v])=>
    '<div class="row"><div class="grow">'+k+'</div><span class="muted">'+v+'</span></div>').join("")||'<p class="muted">কোনো mapping নেই</p>';
  $("stories").innerHTML=state.recentStories.map(s=>
    '<div class="row"><div class="grow">'+s.title+'<br><span class="muted">'+s.sourceName+' · '+(s.publishedAt||"")+(s.takenDown?" · সরানো":"")+(state.breakingPinId===s.id?" · 📌 ব্রেকিং":"")+'</span></div>'+
    '<button class="ghost" data-pin="'+s.id+'">Pin</button>'+
    '<button class="danger" data-takedown="'+s.id+'" data-on="'+(!s.takenDown)+'">'+(s.takenDown?"ফেরাও":"সরাও")+'</button></div>').join("");
  $("pushLog").innerHTML=(state.pushQueue||[]).slice(-5).map(p=>"• "+p.title+" → "+p.target+" ("+p.status+")").join("<br>");
  log("state লোড হয়েছে, config v"+state.configVersion);
}
document.addEventListener("click",async e=>{
  const b=e.target.closest("button"); if(!b) return;
  try{
    if(b.id==="load") await load();
    else if(b.dataset.src){const r=await api("/api/admin/sources/"+b.dataset.src,{method:"POST",body:JSON.stringify({enabled:b.dataset.on==="true"})});log("source বদল, config v"+r.configVersion);await load();}
    else if(b.dataset.pin){const r=await api("/api/admin/breaking",{method:"POST",body:JSON.stringify({storyId:b.dataset.pin})});log("ব্রেকিং pin, config v"+r.configVersion);await load();}
    else if(b.dataset.takedown){const r=await api("/api/admin/takedown",{method:"POST",body:JSON.stringify({storyId:b.dataset.takedown,takenDown:b.dataset.on==="true"})});log("takedown বদল, config v"+r.configVersion);await load();}
    else if(b.id==="mapSave"){const r=await api("/api/admin/category-mapping",{method:"POST",body:JSON.stringify({raw:$("mapRaw").value,category:$("mapCat").value})});log("mapping বসেছে, config v"+r.configVersion);await load();}
    else if(b.id==="pushSend"){const r=await api("/api/admin/push",{method:"POST",body:JSON.stringify({title:$("pushText").value,target:$("pushTarget").value})});log("push queue হয়েছে ("+r.push.status+"), config v"+r.configVersion);await load();}
  }catch(err){log("ভুল: "+err.message)}
});
</script></body></html>`;
