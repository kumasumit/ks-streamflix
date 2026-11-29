package com.ks.streamflix.plugins.web

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.PlaybackMarksApi
import kotlinx.serialization.builtins.serializer

/**
 * The episode after [current] in its series, as the apps choose it: by season and episode number,
 * else by title; null for the last one and when the next one cannot be played now.
 */
internal fun episodeAfter(items: List<Item>, current: Item): Item? {
    val series = current.series ?: return null
    val order = compareBy<Item>({ it.season ?: 0 }, { it.episode ?: 0 }, { it.title }, { it.id })
    val episodes = items.filter { it.kind == ItemKind.EPISODE && it.series == series }.sortedWith(order)
    val after = episodes.dropWhile { it.id != current.id }.drop(1)
        .firstOrNull { current.episode == null || it.episode != current.episode || it.season != current.season }
    return after?.takeIf { it.available }
}

/** The texts of the browser's Skip buttons and Next episode card; [nextIn] holds `{seconds}`. */
internal class GuideTexts(
    val skipIntro: String, val skipRecap: String, val nextIn: String, val playNow: String,
    val watchCredits: String, val stillWatching: String, val keepWatching: String,
)

private fun js(text: String) = ApiV1.json.encodeToString(String.serializer(), text).replace("</", "<\\/")

/**
 * Skip intro, Skip recap and Next episode under the browser's video (specs/plan-skip-intro-next.md,
 * phase 2 train A): the same rules as the apps' player. Marks come from the playback-marks plugin
 * (none without it). S skips, N plays the next episode. How many episodes ran on without input and
 * whether the intro was skipped travel to the next page in its address.
 */
internal fun episodeGuide(item: Item, next: Pair<Item, String>?, durationMs: Long, texts: GuideTexts): String = buildString {
    append("<style>#guide{position:fixed;right:24px;bottom:96px;z-index:10;display:flex;flex-direction:column;gap:.5rem;align-items:flex-end}")
    append("#guide>div{background:#000d;color:#fff;border-radius:14px;padding:.75rem 1rem;max-width:22rem}#guide p{margin:0 0 .5rem}</style><div id=guide aria-live=polite></div>")
    append("<script>(()=>{const v=document.querySelector('video'),box=document.getElementById('guide'),q=new URLSearchParams(location.search);")
    append("const next=").append(next?.let { "{id:${it.first.id},name:${js(it.second)}}" } ?: "null").append(",length=").append(durationMs).append(';')
    append("const s={skipIntro:").append(js(texts.skipIntro)).append(",skipRecap:").append(js(texts.skipRecap)).append(",nextIn:").append(js(texts.nextIn))
    append(",playNow:").append(js(texts.playNow)).append(",watchCredits:").append(js(texts.watchCredits)).append(",stillWatching:").append(js(texts.stillWatching))
    append(",keepWatching:").append(js(texts.keepWatching)).append("};")
    append("const auto=Number(q.get('auto'))||0,skipOnce=q.get('skip')==='1';let marks=[],acted=false,skipped=false,autoDone=false,cancelled=false,left=10000,asking=auto>=3,shown='',part=null,partSince=0,going=false;")
    append("fetch('").append(PlaybackMarksApi.BASE).append("/items/").append(item.id).append("').then(r=>r.ok?r.json():{marks:[]}).then(d=>{marks=d.marks||[]}).catch(()=>{});")
    append("for(const e of ['pointerdown','keydown','touchstart'])addEventListener(e,()=>{acted=true},true);")
    append("const go=()=>{if(!next||going)return;going=true;location.href='/watch/'+next.id+'?auto='+(acted?0:auto+1)+(skipped?'&skip=1':'')};")
    append("const skip=()=>{if(!part)return;acted=true;if(part.kind==='INTRO')skipped=true;v.currentTime=part.endMs/1000};")
    // Drawn again only when what it shows changes, so a button keeps the focus.
    append("const draw=(key,text,buttons)=>{if(key===shown)return;shown=key;box.textContent='';if(!buttons.length)return;const d=document.createElement('div');if(text){const p=document.createElement('p');p.textContent=text;d.appendChild(p)}")
    append("for(const[label,run]of buttons){const b=document.createElement('button');b.type='button';b.textContent=label;b.onclick=run;d.appendChild(b);d.appendChild(document.createTextNode(' '))}box.appendChild(d)};")
    append("if(asking)v.addEventListener('play',()=>{if(asking)v.pause()});")
    append("addEventListener('keydown',e=>{if(e.ctrlKey||e.metaKey||e.altKey)return;if(e.key==='s'||e.key==='S')skip();if(e.key==='n'||e.key==='N')go()});")
    append("v.addEventListener('ended',()=>{if(!cancelled)go()});")
    append("setInterval(()=>{if(asking){v.pause();draw('ask',s.stillWatching,[[s.keepWatching,()=>{asking=false;draw('',null,[]);v.play()}]]);return}")
    append("const t=v.currentTime*1000,d=isFinite(v.duration)&&v.duration>0?v.duration*1000:length;")
    append("const now=marks.find(m=>m.kind!=='CREDITS'&&t>=m.startMs&&t<m.endMs-500)||null;if(now!==part){part=now;partSince=Date.now()}")
    append("if(next&&d>0){const c=marks.find(m=>m.kind==='CREDITS'&&m.startMs<d),from=c?c.startMs:Math.max(d-20000,d/2);if(t>=from){if(!cancelled){if(!v.paused)left-=250;if(left<=0){go();return}")
    append("const n=Math.ceil(left/1000);draw('next'+n,s.nextIn.replace('{seconds}',n)+' · '+next.name,[[s.playNow,go],[s.watchCredits,()=>{cancelled=true;acted=true}]]);return}}else{cancelled=false;left=10000}}")
    append("if(part){if(part.kind==='INTRO'&&skipOnce&&!autoDone){autoDone=true;skipped=true;v.currentTime=part.endMs/1000;return}")
    append("if(Date.now()-partSince<8000){draw('skip'+part.kind,null,[[part.kind==='RECAP'?s.skipRecap:s.skipIntro,skip]]);return}}")
    append("draw('',null,[])},250)})()</script>")
}
