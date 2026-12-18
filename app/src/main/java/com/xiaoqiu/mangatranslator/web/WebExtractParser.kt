package com.xiaoqiu.mangatranslator.web

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

data class WebExtraction(
    val url: String,
    val title: String,
    val images: List<String>,
)

/**
 * 解析内置浏览器 evaluateJavascript 的返回值。
 * WebView 回传的是一个 JSON 字符串字面量（里面再套一层 JSON），这里两种形式都兼容。
 */
object WebExtractParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(raw: String?): WebExtraction? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "null") return null
        val inner: String = try {
            when (val outer = json.parseToJsonElement(trimmed)) {
                is JsonPrimitive -> outer.contentOrNull ?: return null
                else -> trimmed
            }
        } catch (t: Throwable) {
            return null
        }
        val obj: JsonObject = try {
            json.parseToJsonElement(inner).jsonObject
        } catch (t: Throwable) {
            return null
        }
        val url = (obj["url"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            .takeIf { it.startsWith("http://") || it.startsWith("https://") }.orEmpty()
        val title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val imagesElement = obj["images"]
        val images = if (imagesElement is JsonArray) {
            imagesElement.mapNotNull { element ->
                val value = (element as? JsonPrimitive)?.contentOrNull?.trim() ?: return@mapNotNull null
                value.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            }.distinct()
        } else {
            emptyList()
        }
        if (url.isBlank() && images.isEmpty()) return null
        return WebExtraction(url, title, images)
    }
}

/**
 * 注入内置 WebView 的取图脚本：只读取页面当前的 DOM，不请求网络、不滚动页面。
 * 顺序与 [ChapterExtractor] 保持一致：外层大图链接 > <picture> > 懒加载属性 > srcset > src。
 */
object WebExtractScript {
    val JS: String = """
        (function(){
          try {
            var abs=function(u){ try { var a=new URL(u, document.baseURI).href; return /^https?:/i.test(a) ? a : ''; } catch(e){ return ''; } };
            var bad=function(v){ return !v || /^\s*(data:|javascript:|about:|#)/i.test(v) || /(?:placeholder|loading|loader|blank\.|spacer|pixel\.|transparent|lazy)/i.test(v); };
            var out=[]; var seen={};
            var push=function(u){ if(bad(u)) return; var a=abs(u); if(a && !seen[a]){ seen[a]=1; out.push(a); } };
            var largest=function(ss){ if(!ss) return ''; var parts=ss.split(','); var best=''; var bestScore=-1; for(var i=0;i<parts.length;i++){ var p=parts[i].trim(); if(!p || /^data:/i.test(p)) continue; var bits=p.split(/\s+/); var u=bits[0]; var d=(bits[1]||'').toLowerCase(); var sc=0; if(/w$/.test(d)) sc=parseFloat(d)||0; else if(/x$/.test(d)) sc=(parseFloat(d)||1)*1000; if(sc>=bestScore){bestScore=sc;best=u;} } return best; };
            var imgs=document.querySelectorAll('img');
            for(var i=0;i<imgs.length;i++){
              var img=imgs[i]; var picked='';
              var a=img.closest ? img.closest('a[href]') : null;
              if(a){ var h=(a.getAttribute('href')||'').trim(); if(/\.(jpe?g|png|webp|bmp|avif)([?#].*)?$/i.test(h)) picked=h; }
              if(!picked && img.parentElement && img.parentElement.tagName==='PICTURE'){
                var sources=img.parentElement.querySelectorAll('source');
                for(var s=0;s<sources.length;s++){ var src=largest(sources[s].getAttribute('srcset')||sources[s].getAttribute('data-srcset')||''); if(src && !bad(src)){ picked=src; break; } }
              }
              if(!picked){
                var attrs=['data-original','data-src','data-lazy-src','data-lazy','data-echo','data-url','data-actualsrc','data-original-src','data-original-image','data-lazy-img','data-image','data-img','data-pagespeed-lazy-src'];
                for(var k=0;k<attrs.length;k++){ var v=(img.getAttribute(attrs[k])||'').trim(); if(v && !bad(v)){ picked=v; break; } }
              }
              if(!picked){ var ss=largest(img.getAttribute('data-srcset')||img.getAttribute('srcset')||''); if(ss && !bad(ss)) picked=ss; }
              if(!picked){ var sv=(img.getAttribute('src')||'').trim(); if(sv && !bad(sv)) picked=sv; }
              if(picked) push(picked);
            }
            return JSON.stringify({url: location.href, title: document.title, images: out});
          } catch(e) { return JSON.stringify({url: location.href, title: document.title, images: [], error: String(e)}); }
        })()
    """.trimIndent()
}
