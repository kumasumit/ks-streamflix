package com.ks.streamflix.plugins.web

import com.ks.streamflix.api.ApiV1

/** The server's refusals the player shows, as a script's object, in the page's language. */
fun playerMessages(text: (key: String) -> String): String =
    listOf("transcode.error.busy", "transcode.error.noFfmpeg", "transcode.error.failed")
        .joinToString(",", "{", "}") { "'$it':" + ApiV1.json.encodeToString(kotlinx.serialization.serializer<String>(), text(it)) }

/**
 * The script of a watch page: it fills the page's `<video data-src>`, `#unsupported` and `#plot`
 * for item [id], with [messages] from [playerMessages]. [csrf]: a page whose changes must carry a
 * header ([name] to value), as on the browser listener (specs/browser-remote.md); the value must be
 * safe inside a script's quotes.
 */
fun playerScript(id: Long, messages: String, csrf: Pair<String, String>? = null): String = buildString {
    val header = csrf?.let { ",'${it.first}':'${it.second}'" }.orEmpty()
    val remove = csrf?.let { ",headers:{'${it.first}':'${it.second}'}" }.orEmpty()
    append("(async()=>{const id=$id,v=document.querySelector('video');")
    // What this browser plays, for the transcode plugin's decision; without the plugin, the file as it is.
    append("const c=t=>v.canPlayType(t)!=='';const p={containers:['mp4','m4v'].concat(c('video/webm')?['webm']:[]),")
    append("videoCodecs:[['h264','video/mp4; codecs=\"avc1.640028\"'],['hevc','video/mp4; codecs=\"hvc1.1.6.L93.B0\"'],['vp9','video/webm; codecs=\"vp9\"'],['av1','video/mp4; codecs=\"av01.0.05M.08\"']].filter(x=>c(x[1])).map(x=>x[0]),")
    append("audioCodecs:[['aac','audio/mp4; codecs=\"mp4a.40.2\"'],['mp3','audio/mpeg'],['opus','audio/webm; codecs=\"opus\"'],['flac','audio/flac'],['ac3','audio/mp4; codecs=\"ac-3\"'],['eac3','audio/mp4; codecs=\"ec-3\"']].filter(x=>c(x[1])).map(x=>x[0]),")
    append("maxHeight:Math.round(screen.height*devicePixelRatio)};let sid=null;")
    // The server's refusals, in the page's language.
    append("const msgs=").append(messages.replace("</", "<\\/")).append(";")
    append("try{const r=await fetch('/api/v1/plugins/transcode/items/'+id+'/playback',{method:'POST',headers:{'Content-Type':'application/json'$header},body:JSON.stringify({profile:p})});")
    append("if(r.ok){const d=await r.json();sid=d.sessionId;if(d.method==='direct'||c('application/vnd.apple.mpegurl')){v.src=d.path;if(d.method!=='direct'&&d.startMs)v.addEventListener('loadedmetadata',()=>{v.currentTime=d.startMs/1000},{once:true})}else{const mp4=d.path.replace('index.m3u8','stream.mp4');v.src=mp4+'?at='+(d.startMs/1000);v.addEventListener('seeking',()=>{const t=v.currentTime,b=v.buffered;for(let i=0;i<b.length;i++)if(t>=b.start(i)&&t<=b.end(i))return;v.src=mp4+'?at='+t;v.play().catch(()=>{})})}}")
    append("else if(r.status===404){v.src=v.dataset.src}else{const e=await r.json().catch(()=>({}));const u=document.getElementById('unsupported');u.textContent=(msgs[e.code]||u.textContent);u.hidden=false}}catch(e){v.src=v.dataset.src}")
    append("addEventListener('pagehide',()=>{if(sid)fetch('/api/v1/plugins/transcode/sessions/'+sid,{method:'DELETE',keepalive:true$remove})});")
    append("try{const d=await (await fetch('/api/v1/items/'+id+'/details')).json();if(d.plot)document.getElementById('plot').textContent=d.plot}catch(e){}")
    append("try{const r=await fetch('/api/v1/plugins/subtitles/items/'+id);if(r.ok){(await r.json()).tracks.forEach((t,i)=>{const e=document.createElement('track');")
    append("e.kind='subtitles';e.label=t.label;if(t.language)e.srclang=t.language;e.src=t.path;if(t.default)e.default=true;v.appendChild(e)})}}catch(e){}})()")
}
