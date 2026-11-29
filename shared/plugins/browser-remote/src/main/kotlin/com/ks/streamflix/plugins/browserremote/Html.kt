package com.ks.streamflix.plugins.browserremote

import com.ks.streamflix.server.lang.Language
import com.ks.streamflix.server.plugin.LANG_COOKIE
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall

internal fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

internal fun ApplicationCall.language(): Language = Language.resolve(request.cookies[LANG_COOKIE], request.headers[HttpHeaders.AcceptLanguage])

/** A whole page, in the style of the other pages. [body] is already escaped. */
internal fun html(lang: Language, title: String, body: String): String =
    "<!doctype html><html lang=${lang.code}><head><meta charset=utf-8><meta name=viewport content=\"width=device-width, initial-scale=1\">" +
        // No icon request, which would be a "not found" from a visitor not yet signed in.
        "<link rel=icon href=\"data:,\"><title>${esc(title)}</title><style>$CSS</style></head><body>$body</body></html>"

private const val CSS = ":root{color-scheme:light dark}body{font:15px/1.5 ui-sans-serif,system-ui,-apple-system,\"Segoe UI\",\"Noto Sans Devanagari\",sans-serif;" +
    "max-width:800px;margin:0 auto;padding:1.5rem;overflow-wrap:anywhere}.m{opacity:.7;font-size:13px}.e{color:#dc2626}.n{color:#16a34a}code{font-size:13px}" +
    "form{margin:.75rem 0}label{display:block;margin:.5rem 0}button,input,select{height:2.25rem;padding:0 .75rem;font:inherit;max-width:100%;box-sizing:border-box}" +
    "input[type=password],input[type=text],select{width:100%}input[type=checkbox]{height:auto;margin-right:.5rem}ul{padding:0}" +
    "li{display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:.5rem 1rem;list-style:none;padding:.35rem 0}li form{margin:0}" +
    "nav a{margin-right:.75rem}nav form{display:inline}h2{font-size:1.05rem;margin:1.5rem 0 .25rem}ul.l{padding-left:1.2rem}ul.l li{display:list-item;list-style:disc}" +
    "video,img.photo{width:100%;max-height:70vh;background:#000;object-fit:contain}img.thumb{width:40px;height:60px;object-fit:cover;vertical-align:middle;margin-right:.75rem}" +
    ".grid{display:grid;gap:.75rem;grid-template-columns:repeat(auto-fill,minmax(140px,1fr))}.grid img{width:100%;aspect-ratio:1;object-fit:cover}"
