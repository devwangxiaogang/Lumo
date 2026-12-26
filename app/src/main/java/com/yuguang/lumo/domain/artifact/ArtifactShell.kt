package com.yuguang.lumo.domain.artifact

/**
 * 造物断网沙盒外壳：
 * 1. 强制注入严格的离线 CSP（禁外网连接 / 禁外链资源 / 禁子框架）；
 * 2. 注入双皮肤与日夜主题 CSS 变量 + `window.LUMO_THEME`；
 * 3. 为 SVG 提供自适应纸面容器，为 Mermaid 提供纯离线内联 JS→SVG 渲染器（零 CDN）。
 */
object ArtifactShell {

    const val OFFLINE_CSP =
        "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
            "img-src data: blob:; font-src data:; media-src data: blob:; connect-src 'none'; frame-src 'none';"

    private val HEAD_OPEN_REGEX = Regex("""<head(?:\s[^>]*)?>""", RegexOption.IGNORE_CASE)
    private val HTML_OPEN_REGEX = Regex("""<html(?:\s[^>]*)?>""", RegexOption.IGNORE_CASE)
    private val BODY_OPEN_REGEX = Regex("""<body(?:\s[^>]*)?>""", RegexOption.IGNORE_CASE)

    /** 将原始造物代码包装成可直接交给 WebView 加载的完整离线 HTML 文档。 */
    fun wrap(kind: ArtifactKind, code: String, theme: ArtifactThemeTokens): String = when (kind) {
        ArtifactKind.HTML -> wrapHtml(code, theme)
        ArtifactKind.SVG -> wrapSvg(code, theme)
        ArtifactKind.MERMAID -> wrapMermaid(code, theme)
    }

    /** 主题或皮肤变化时，在不重载 WebView 的前提下热更新 CSS 变量与 `window.LUMO_THEME`。 */
    fun themeUpdateScript(theme: ArtifactThemeTokens): String {
        val json = themeJson(theme)
        return buildString {
            append("(function(){var t=")
            append(json)
            append(";var r=document.documentElement;if(!r)return;")
            append("r.style.setProperty('--lumo-bg',t.bg);")
            append("r.style.setProperty('--lumo-surface',t.surface);")
            append("r.style.setProperty('--lumo-surface-variant',t.surfaceVariant);")
            append("r.style.setProperty('--lumo-ink',t.ink);")
            append("r.style.setProperty('--lumo-sub',t.subInk);")
            append("r.style.setProperty('--lumo-primary',t.primary);")
            append("r.style.setProperty('--lumo-accent',t.cinnabar);")
            append("r.style.setProperty('--lumo-cinnabar',t.cinnabar);")
            append("r.style.setProperty('--lumo-gold',t.gold);")
            append("r.style.setProperty('--lumo-outline',t.outline);")
            append("r.style.setProperty('--lumo-skin',JSON.stringify(t.skinId));")
            append("r.style.colorScheme=t.dark?'dark':'light';")
            append("r.setAttribute('data-lumo-skin',t.skinId);")
            append("r.setAttribute('data-lumo-dark',t.dark?'1':'0');")
            append("window.LUMO_THEME=t;")
            append("try{window.dispatchEvent(new CustomEvent('lumo-theme-change',{detail:t}));}catch(e){}")
            append("})();")
        }
    }

    private fun wrapHtml(code: String, theme: ArtifactThemeTokens): String {
        val injectedHead = buildHeadInjection(theme)
        val isFullDoc = code.contains("<!doctype", ignoreCase = true) ||
            code.contains("<html", ignoreCase = true)
        if (!isFullDoc) {
            return buildString {
                append("<!DOCTYPE html><html lang=\"zh-CN\" data-lumo-skin=\"")
                append(escapeAttr(theme.skinId))
                append("\" data-lumo-dark=\"")
                append(if (theme.dark) "1" else "0")
                append("\"><head>")
                append(injectedHead)
                append("<style>")
                append(BASE_FRAGMENT_CSS)
                append("</style></head><body>")
                append(code)
                append("</body></html>")
            }
        }
        HEAD_OPEN_REGEX.find(code)?.let { match ->
            return code.substring(0, match.range.last + 1) + injectedHead + code.substring(match.range.last + 1)
        }
        HTML_OPEN_REGEX.find(code)?.let { match ->
            return code.substring(0, match.range.last + 1) + "<head>" + injectedHead + "</head>" + code.substring(match.range.last + 1)
        }
        BODY_OPEN_REGEX.find(code)?.let { match ->
            return code.substring(0, match.range.first) + "<head>" + injectedHead + "</head>" + code.substring(match.range.first)
        }
        return "<head>$injectedHead</head>$code"
    }

    private fun wrapSvg(code: String, theme: ArtifactThemeTokens): String = buildString {
        append("<!DOCTYPE html><html lang=\"zh-CN\" data-lumo-skin=\"")
        append(escapeAttr(theme.skinId))
        append("\" data-lumo-dark=\"")
        append(if (theme.dark) "1" else "0")
        append("\"><head>")
        append(buildHeadInjection(theme))
        append(
            """
            <style>
            html,body{margin:0;padding:0;min-height:100vh;background:var(--lumo-bg);color:var(--lumo-ink);display:flex;align-items:center;justify-content:center;overflow:auto;font-family:system-ui,-apple-system,sans-serif;}
            .lumo-svg-stage{box-sizing:border-box;width:100%;min-height:100vh;padding:20px;display:flex;align-items:center;justify-content:center;}
            .lumo-svg-stage svg{max-width:100%;max-height:88vh;height:auto;border-radius:14px;background:var(--lumo-surface);box-shadow:0 6px 24px rgba(0,0,0,0.08);border:1px solid var(--lumo-outline);padding:12px;}
            </style>
            </head><body><main class="lumo-svg-stage">
            """.trimIndent(),
        )
        append(code)
        append("</main></body></html>")
    }

    private fun wrapMermaid(code: String, theme: ArtifactThemeTokens): String {
        val safeSource = jsStringLiteral(code)
        return buildString {
            append("<!DOCTYPE html><html lang=\"zh-CN\" data-lumo-skin=\"")
            append(escapeAttr(theme.skinId))
            append("\" data-lumo-dark=\"")
            append(if (theme.dark) "1" else "0")
            append("\"><head>")
            append(buildHeadInjection(theme))
            append("<style>")
            append(MERMAID_CSS)
            append("</style></head><body>")
            append("<div class=\"m-wrap\"><div id=\"m-stage\" class=\"m-stage\"></div>")
            append("<pre id=\"m-fallback\" class=\"m-fallback\" style=\"display:none\"></pre></div>")
            append("<script>var __LUMO_MERMAID_SRC__=")
            append(safeSource)
            append(";")
            append(MERMAID_RENDERER_JS)
            append("</script></body></html>")
        }
    }

    private fun buildHeadInjection(theme: ArtifactThemeTokens): String = buildString {
        append("<meta charset=\"utf-8\">")
        append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=4,user-scalable=yes\">")
        append("<meta http-equiv=\"Content-Security-Policy\" content=\"")
        append(OFFLINE_CSP)
        append("\">")
        append("<style id=\"lumo-theme-vars\">:root{")
        append("--lumo-bg:").append(escapeCssColor(theme.bg)).append(';')
        append("--lumo-surface:").append(escapeCssColor(theme.surface)).append(';')
        append("--lumo-surface-variant:").append(escapeCssColor(theme.surfaceVariant)).append(';')
        append("--lumo-ink:").append(escapeCssColor(theme.ink)).append(';')
        append("--lumo-sub:").append(escapeCssColor(theme.subInk)).append(';')
        append("--lumo-primary:").append(escapeCssColor(theme.primary)).append(';')
        append("--lumo-accent:").append(escapeCssColor(theme.cinnabar)).append(';')
        append("--lumo-cinnabar:").append(escapeCssColor(theme.cinnabar)).append(';')
        append("--lumo-gold:").append(escapeCssColor(theme.gold)).append(';')
        append("--lumo-outline:").append(escapeCssColor(theme.outline)).append(';')
        append("--lumo-skin:\"").append(escapeAttr(theme.skinId)).append("\";")
        append("color-scheme:").append(if (theme.dark) "dark" else "light").append(';')
        append("}</style>")
        append("<script>window.LUMO_THEME=").append(themeJson(theme)).append(";</script>")
    }

    private fun themeJson(theme: ArtifactThemeTokens): String = buildString {
        append('{')
        append("\"bg\":").append(jsStringLiteral(theme.bg)).append(',')
        append("\"surface\":").append(jsStringLiteral(theme.surface)).append(',')
        append("\"surfaceVariant\":").append(jsStringLiteral(theme.surfaceVariant)).append(',')
        append("\"ink\":").append(jsStringLiteral(theme.ink)).append(',')
        append("\"subInk\":").append(jsStringLiteral(theme.subInk)).append(',')
        append("\"primary\":").append(jsStringLiteral(theme.primary)).append(',')
        append("\"cinnabar\":").append(jsStringLiteral(theme.cinnabar)).append(',')
        append("\"gold\":").append(jsStringLiteral(theme.gold)).append(',')
        append("\"outline\":").append(jsStringLiteral(theme.outline)).append(',')
        append("\"skinId\":").append(jsStringLiteral(theme.skinId)).append(',')
        append("\"dark\":").append(if (theme.dark) "true" else "false")
        append('}')
    }

    private fun escapeCssColor(raw: String): String =
        raw.filter { it.isLetterOrDigit() || it in "#().,% -" }.ifBlank { "#000000" }

    private fun escapeAttr(raw: String): String =
        raw.replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

    internal fun jsStringLiteral(raw: String): String = buildString(raw.length + 16) {
        append('"')
        for (ch in raw) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '<' -> append("\\u003C")
                '>' -> append("\\u003E")
                '\u2028' -> append("\\u2028")
                '\u2029' -> append("\\u2029")
                else -> append(ch)
            }
        }
        append('"')
    }

    private const val BASE_FRAGMENT_CSS =
        "*,*::before,*::after{box-sizing:border-box;}" +
            "html,body{margin:0;padding:0;background:var(--lumo-bg);color:var(--lumo-ink);" +
            "font-family:system-ui,-apple-system,sans-serif;line-height:1.5;}" +
            "body{padding:16px;}" +
            "button,input,select,textarea{font:inherit;color:var(--lumo-ink);}" +
            "a{color:var(--lumo-primary);}"

    private const val MERMAID_CSS =
        "*{box-sizing:border-box;}" +
            "html,body{margin:0;padding:0;min-height:100vh;background:var(--lumo-bg);color:var(--lumo-ink);" +
            "font-family:system-ui,-apple-system,sans-serif;}" +
            ".m-wrap{padding:16px;min-height:100vh;display:flex;flex-direction:column;align-items:center;justify-content:center;}" +
            ".m-stage{width:100%;overflow:auto;display:flex;justify-content:center;align-items:center;}" +
            ".m-stage svg{max-width:100%;height:auto;background:var(--lumo-surface);border:1px solid var(--lumo-outline);" +
            "border-radius:16px;padding:12px;box-shadow:0 6px 22px rgba(0,0,0,0.08);}" +
            ".m-fallback{width:100%;max-width:680px;white-space:pre-wrap;word-break:break-word;margin:0;padding:16px;" +
            "background:var(--lumo-surface);border:1px solid var(--lumo-outline);border-radius:14px;" +
            "font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:13px;line-height:1.55;color:var(--lumo-ink);}" +
            ".m-note{font-size:12px;color:var(--lumo-sub);margin-bottom:8px;text-align:center;}"

    /** 纯离线 Mermaid → SVG 渲染引擎（flowchart / graph / sequenceDiagram / pie / mindmap）。 */
    private const val MERMAID_RENDERER_JS = """
(function(){
  var NS="http://www.w3.org/2000/svg";
  function el(tag,attrs,parent){
    var n=document.createElementNS(NS,tag);
    if(attrs){for(var k in attrs){if(attrs.hasOwnProperty(k))n.setAttribute(k,String(attrs[k]));}}
    if(parent)parent.appendChild(n);
    return n;
  }
  function css(name,fb){
    try{var v=getComputedStyle(document.documentElement).getPropertyValue(name).trim();return v||fb;}catch(e){return fb;}
  }
  function pal(){
    return {
      bg:css('--lumo-bg','#F2EADA'),
      surface:css('--lumo-surface','#FAF5EA'),
      variant:css('--lumo-surface-variant','#EDE6D6'),
      ink:css('--lumo-ink','#232A26'),
      sub:css('--lumo-sub','#4C574F'),
      primary:css('--lumo-primary','#35626E'),
      cinnabar:css('--lumo-cinnabar','#B23A2E'),
      gold:css('--lumo-gold','#B08A4A'),
      outline:css('--lumo-outline','#D9D2C0')
    };
  }
  function cleanLines(src){
    return String(src||'').replace(/\r\n?/g,'\n').split('\n').map(function(l){return l.replace(/\s+$/,'');})
      .filter(function(l){var t=l.trim();return t.length>0 && t.indexOf('%%')!==0;});
  }
  function showFallback(src,note){
    var st=document.getElementById('m-stage');
    var fb=document.getElementById('m-fallback');
    if(st)st.innerHTML='';
    if(fb){
      fb.style.display='block';
      fb.textContent=(note?note+'\n\n':'')+src;
    }
  }
  function estW(txt,minW){
    var w=0;
    for(var i=0;i<txt.length;i++){w+=txt.charCodeAt(i)>255?14:8.2;}
    return Math.max(minW||86,Math.min(240,w+28));
  }
  function parseNodeToken(tok){
    tok=tok.trim();
    if(!tok)return null;
    var m;
    if((m=tok.match(/^([A-Za-z0-9_\-]+)\s*\(\[([^\]]+)\]\)$/))){return {id:m[1],label:m[2].trim(),shape:'pill'};}
    if((m=tok.match(/^([A-Za-z0-9_\-]+)\s*\{([^}]+)\}$/))){return {id:m[1],label:m[2].trim(),shape:'diamond'};}
    if((m=tok.match(/^([A-Za-z0-9_\-]+)\s*\(([^)]+)\)$/))){return {id:m[1],label:m[2].trim(),shape:'round'};}
    if((m=tok.match(/^([A-Za-z0-9_\-]+)\s*\[([^\]]+)\]$/))){return {id:m[1],label:m[2].trim(),shape:'rect'};}
    if((m=tok.match(/^([A-Za-z0-9_\-]+)$/))){return {id:m[1],label:m[1],shape:'rect'};}
    return null;
  }
  function renderFlow(lines,dir){
    var nodes={},order=[],edges=[];
    function ensure(tok){
      var p=parseNodeToken(tok);
      if(!p)return null;
      if(!nodes[p.id]){nodes[p.id]={id:p.id,label:p.label,shape:p.shape,indeg:0,level:0};order.push(p.id);}
      else if(p.label!==p.id){nodes[p.id].label=p.label;nodes[p.id].shape=p.shape;}
      return p.id;
    }
    var edgeRe=/^(.*?)\s*(-->\|[^|]*\||-\.->\|[^|]*\||==>\|[^|]*\||--\s+[^-]+?\s+-->|-->|-\.->|==>)\s*(.*)$/;
    for(var i=1;i<lines.length;i++){
      var line=lines[i].trim();
      if(/^(subgraph|end|classDef|class|style|linkStyle|click)\b/i.test(line))continue;
      var m=line.match(edgeRe);
      if(m){
        var lhs=m[1].trim(),op=m[2].trim(),rhs=m[3].trim();
        var lbl='',kind='solid';
        if(op.indexOf('-.->')===0)kind='dash';
        else if(op.indexOf('==>')===0)kind='thick';
        var pm=op.match(/\|([^|]*)\|/);
        if(pm)lbl=pm[1].trim();
        else{var dm=op.match(/^--\s+(.+?)\s+-->/);if(dm)lbl=dm[1].trim();}
        var a=ensure(lhs),b=ensure(rhs);
        if(a&&b){edges.push({from:a,to:b,label:lbl,kind:kind});nodes[b].indeg++;}
      }else{
        ensure(line);
      }
    }
    if(!order.length)return null;
    var q=[];
    order.forEach(function(id){if(nodes[id].indeg===0)q.push(id);});
    if(!q.length)q.push(order[0]);
    var seen={},guard=0;
    while(q.length&&guard++<2000){
      var u=q.shift();
      if(seen[u]>3)continue;
      seen[u]=(seen[u]||0)+1;
      edges.forEach(function(e){
        if(e.from===u){
          var nl=nodes[u].level+1;
          if(nl>nodes[e.to].level&&nl<order.length){nodes[e.to].level=nl;q.push(e.to);}
        }
      });
    }
    var layers=[],maxL=0;
    order.forEach(function(id){maxL=Math.max(maxL,nodes[id].level);});
    for(var l=0;l<=maxL;l++)layers.push([]);
    order.forEach(function(id){layers[nodes[id].level].push(nodes[id]);});
    var horiz=(dir==='LR'||dir==='RL');
    var pad=34,gapMain=horiz?82:64,gapCross=28,nodeH=42;
    var pos={},maxW=0,maxH=0;
    layers.forEach(function(arr,li){
      var totalCross=0;
      arr.forEach(function(n){n.w=estW(n.label,90);n.h=n.shape==='diamond'?58:nodeH;totalCross+=(horiz?n.h:n.w);});
      totalCross+=Math.max(0,arr.length-1)*gapCross;
      var cur=0;
      arr.forEach(function(n){
        var mainIdx=dir==='RL'?(maxL-li):li;
        if(horiz){
          var x=pad+mainIdx*(160+gapMain);
          var y=pad+cur;
          pos[n.id]={x:x,y:y,w:n.w,h:n.h,cx:x+n.w/2,cy:y+n.h/2};
          cur+=n.h+gapCross;
        }else{
          var x2=pad+cur;
          var y2=pad+mainIdx*(nodeH+gapMain);
          pos[n.id]={x:x2,y:y2,w:n.w,h:n.h,cx:x2+n.w/2,cy:y2+n.h/2};
          cur+=n.w+gapCross;
        }
        maxW=Math.max(maxW,pos[n.id].x+n.w+pad);
        maxH=Math.max(maxH,pos[n.id].y+n.h+pad);
      });
    });
    if(!horiz){
      layers.forEach(function(arr){
        var minX=1e9,maxX=-1e9;
        arr.forEach(function(n){var p=pos[n.id];minX=Math.min(minX,p.x);maxX=Math.max(maxX,p.x+p.w);});
        var shift=(maxW-(maxX-minX))/2-minX;
        arr.forEach(function(n){var p=pos[n.id];p.x+=shift;p.cx+=shift;});
      });
    }
    var c=pal();
    var svg=el('svg',{viewBox:'0 0 '+Math.ceil(maxW)+' '+Math.ceil(maxH),width:Math.ceil(maxW),height:Math.ceil(maxH)});
    var defs=el('defs',{},svg);
    var mk=el('marker',{id:'m-arrow',markerWidth:9,markerHeight:9,refX:8,refY:4.5,orient:'auto'},defs);
    el('path',{d:'M0,1 L8,4.5 L0,8 Z',fill:c.primary},mk);
    var eg=el('g',{},svg);
    edges.forEach(function(e){
      var a=pos[e.from],b=pos[e.to];if(!a||!b)return;
      var d,mx,my;
      if(horiz){
        var x1=dir==='RL'?a.x:a.x+a.w,y1=a.cy,x2=dir==='RL'?b.x+b.w:b.x,y2=b.cy;
        var dx=(x2-x1)*0.5;
        d='M'+x1+','+y1+' C'+(x1+dx)+','+y1+' '+(x2-dx)+','+y2+' '+x2+','+y2;
        mx=(x1+x2)/2;my=(y1+y2)/2-6;
      }else{
        var sx=a.cx,sy=a.y+a.h,tx=b.cx,ty=b.y;
        var dy=(ty-sy)*0.5;
        d='M'+sx+','+sy+' C'+sx+','+(sy+dy)+' '+tx+','+(ty-dy)+' '+tx+','+ty;
        mx=(sx+tx)/2;my=(sy+ty)/2-4;
      }
      var attrs={d:d,fill:'none',stroke:e.kind==='thick'?c.cinnabar:c.primary,'stroke-width':e.kind==='thick'?2.4:1.7,'marker-end':'url(#m-arrow)'};
      if(e.kind==='dash')attrs['stroke-dasharray']='5,4';
      el('path',attrs,eg);
      if(e.label){
        var tw=estW(e.label,24)-14;
        el('rect',{x:mx-tw/2,y:my-10,width:tw,height:16,rx:6,fill:c.surface,stroke:c.outline,'stroke-width':0.8},eg);
        var lt=el('text',{x:mx,y:my+2,'text-anchor':'middle','font-size':11,fill:c.sub},eg);
        lt.textContent=e.label;
      }
    });
    var ng=el('g',{},svg);
    order.forEach(function(id){
      var n=nodes[id],p=pos[id];
      var stroke=n.shape==='diamond'?c.cinnabar:c.primary;
      if(n.shape==='diamond'){
        var pts=p.cx+','+p.y+' '+(p.x+p.w)+','+p.cy+' '+p.cx+','+(p.y+p.h)+' '+p.x+','+p.cy;
        el('polygon',{points:pts,fill:c.variant,stroke:stroke,'stroke-width':1.8},ng);
      }else{
        var rx=n.shape==='pill'?p.h/2:(n.shape==='round'?14:8);
        el('rect',{x:p.x,y:p.y,width:p.w,height:p.h,rx:rx,ry:rx,fill:c.variant,stroke:stroke,'stroke-width':1.6},ng);
      }
      var tx=el('text',{x:p.cx,y:p.cy+4.5,'text-anchor':'middle','font-size':13,fill:c.ink,'font-weight':'500'},ng);
      tx.textContent=n.label;
    });
    return svg;
  }
  function renderSequence(lines){
    var actors=[],actorIdx={},msgs=[];
    function ensure(name){
      name=name.trim();if(!name)return -1;
      if(actorIdx[name]===undefined){actorIdx[name]=actors.length;actors.push(name);}
      return actorIdx[name];
    }
    for(var i=1;i<lines.length;i++){
      var line=lines[i].trim();
      var pm=line.match(/^(?:participant|actor)\s+(.+?)(?:\s+as\s+(.+))?$/i);
      if(pm){ensure((pm[2]||pm[1]).trim());continue;}
      var mm=line.match(/^([^:\->]+?)\s*(->>|-->>|->|-->)\s*([^:]+?)\s*:\s*(.*)$/);
      if(mm){
        var a=ensure(mm[1]),b=ensure(mm[3]);
        if(a>=0&&b>=0)msgs.push({from:a,to:b,dash:mm[2].indexOf('--')===0,text:mm[4].trim()});
      }
    }
    if(!actors.length)return null;
    var gapX=148,pad=34,boxW=112,boxH=36,rowH=48;
    var W=Math.max(320,pad*2+actors.length*gapX);
    var topY=pad+boxH,endY=topY+30+msgs.length*rowH+20;
    var H=endY+24;
    var c=pal();
    var svg=el('svg',{viewBox:'0 0 '+W+' '+H,width:W,height:H});
    var defs=el('defs',{},svg);
    var mk=el('marker',{id:'s-arrow',markerWidth:8,markerHeight:8,refX:7,refY:4,orient:'auto'},defs);
    el('path',{d:'M0,1 L7,4 L0,7 Z',fill:c.cinnabar},mk);
    function ax(idx){return pad+idx*gapX+gapX/2;}
    actors.forEach(function(name,idx){
      var x=ax(idx);
      el('line',{x1:x,y1:topY,x2:x,y2:endY,stroke:c.outline,'stroke-width':1.5,'stroke-dasharray':'5,4'},svg);
      el('rect',{x:x-boxW/2,y:pad,width:boxW,height:boxH,rx:10,fill:c.variant,stroke:c.primary,'stroke-width':1.6},svg);
      var t=el('text',{x:x,y:pad+22,'text-anchor':'middle','font-size':12.5,fill:c.ink,'font-weight':'600'},svg);
      t.textContent=name;
    });
    msgs.forEach(function(m,idx){
      var y=topY+36+idx*rowH,x1=ax(m.from),x2=ax(m.to);
      if(m.from===m.to){
        el('path',{d:'M'+x1+','+(y-8)+' C'+(x1+44)+','+(y-8)+' '+(x1+44)+','+(y+16)+' '+x1+','+(y+16),fill:'none',stroke:c.cinnabar,'stroke-width':1.6,'marker-end':'url(#s-arrow)'},svg);
        var lt=el('text',{x:x1+40,y:y+8,'font-size':11.5,fill:c.ink},svg);lt.textContent=m.text;
      }else{
        var la={x1:x1,y1:y,x2:x2,y2:y,stroke:c.cinnabar,'stroke-width':1.6,'marker-end':'url(#s-arrow)'};
        if(m.dash)la['stroke-dasharray']='5,4';
        el('line',la,svg);
        var mid=(x1+x2)/2;
        var t=el('text',{x:mid,y:y-7,'text-anchor':'middle','font-size':11.5,fill:c.ink},svg);t.textContent=m.text;
      }
    });
    return svg;
  }
  function renderPie(lines){
    var title='',items=[];
    var tm=lines[0].match(/^pie(?:\s+showData)?\s+title\s+(.+)$/i);
    if(tm)title=tm[1].trim();
    for(var i=1;i<lines.length;i++){
      var l=lines[i].trim();
      var tl=l.match(/^title\s+(.+)$/i);
      if(tl){title=tl[1].trim();continue;}
      var im=l.match(/^"([^"]+)"\s*:\s*([0-9]+(?:\.[0-9]+)?)$/);
      if(im)items.push({label:im[1],val:parseFloat(im[2])});
    }
    if(!items.length)return null;
    var total=items.reduce(function(s,it){return s+Math.max(0,it.val);},0);
    if(total<=0)return null;
    var c=pal();
    var colors=[c.primary,c.cinnabar,c.gold,'#5B8A72','#7A6898','#C87E52','#4F7EA0'];
    var W=420,H=Math.max(260,100+items.length*26+(title?24:0));
    var svg=el('svg',{viewBox:'0 0 '+W+' '+H,width:W,height:H});
    var cy=H/2+(title?12:0),cx=118,r=82,ir=42;
    if(title){
      var tt=el('text',{x:W/2,y:28,'text-anchor':'middle','font-size':15,'font-weight':'600',fill:c.ink},svg);
      tt.textContent=title;
    }
    var ang=-Math.PI/2;
    items.forEach(function(it,idx){
      var frac=it.val/total,a2=ang+frac*Math.PI*2;
      var x1=cx+r*Math.cos(ang),y1=cy+r*Math.sin(ang);
      var x2=cx+r*Math.cos(a2),y2=cy+r*Math.sin(a2);
      var xi1=cx+ir*Math.cos(a2),yi1=cy+ir*Math.sin(a2);
      var xi2=cx+ir*Math.cos(ang),yi2=cy+ir*Math.sin(ang);
      var large=frac>0.5?1:0;
      var col=colors[idx%colors.length];
      if(frac>=0.9999){
        el('circle',{cx:cx,cy:cy,r:r,fill:col},svg);
        el('circle',{cx:cx,cy:cy,r:ir,fill:c.surface},svg);
      }else{
        var d='M'+x1+','+y1+' A'+r+','+r+' 0 '+large+',1 '+x2+','+y2+' L'+xi1+','+yi1+' A'+ir+','+ir+' 0 '+large+',0 '+xi2+','+yi2+' Z';
        el('path',{d:d,fill:col,stroke:c.surface,'stroke-width':1.5},svg);
      }
      var ly=cy-(items.length*22)/2+idx*24+10;
      el('rect',{x:228,y:ly-10,width:12,height:12,rx:3,fill:col},svg);
      var lb=el('text',{x:248,y:ly,'font-size':12.5,fill:c.ink},svg);
      lb.textContent=it.label+' ('+Math.round(frac*100)+'%)';
      ang=a2;
    });
    return svg;
  }
  function renderMindmap(lines){
    var nodes=[],stack=[];
    for(var i=1;i<lines.length;i++){
      var raw=lines[i];
      var indent=raw.search(/\S/);
      if(indent<0)continue;
      var label=raw.trim().replace(/^[\(\[\{]+|[\)\]\}]+$/g,'').trim();
      var node={label:label,indent:indent,children:[],depth:0};
      while(stack.length&&stack[stack.length-1].indent>=indent)stack.pop();
      if(stack.length){node.depth=stack[stack.length-1].depth+1;stack[stack.length-1].children.push(node);}
      else nodes.push(node);
      stack.push(node);
    }
    if(!nodes.length)return null;
    var row=0,all=[];
    function place(n){
      n.w=estW(n.label,76);n.h=32;
      if(!n.children.length){n.y=row++;}
      else{n.children.forEach(place);n.y=(n.children[0].y+n.children[n.children.length-1].y)/2;}
      all.push(n);
    }
    nodes.forEach(place);
    var gapX=156,gapY=48,pad=28,maxD=0;
    all.forEach(function(n){maxD=Math.max(maxD,n.depth);});
    var W=pad*2+(maxD+1)*gapX,H=Math.max(180,pad*2+row*gapY);
    var c=pal();
    var svg=el('svg',{viewBox:'0 0 '+W+' '+H,width:W,height:H});
    function drawEdges(n){
      var x1=pad+n.depth*gapX+n.w,y1=pad+n.y*gapY+n.h/2;
      n.children.forEach(function(ch){
        var x2=pad+ch.depth*gapX,y2=pad+ch.y*gapY+ch.h/2,mx=(x1+x2)/2;
        el('path',{d:'M'+x1+','+y1+' C'+mx+','+y1+' '+mx+','+y2+' '+x2+','+y2,fill:'none',stroke:ch.depth===1?c.cinnabar:c.primary,'stroke-width':1.6},svg);
        drawEdges(ch);
      });
    }
    nodes.forEach(drawEdges);
    all.forEach(function(n){
      var x=pad+n.depth*gapX,y=pad+n.y*gapY;
      el('rect',{x:x,y:y,width:n.w,height:n.h,rx:10,fill:n.depth===0?c.primary:c.variant,stroke:n.depth===0?c.primary:c.outline,'stroke-width':1.4},svg);
      var t=el('text',{x:x+n.w/2,y:y+20,'text-anchor':'middle','font-size':12.5,fill:n.depth===0?c.surface:c.ink,'font-weight':n.depth===0?'600':'400'},svg);
      t.textContent=n.label;
    });
    return svg;
  }
  function render(){
    var src=window.__LUMO_MERMAID_SRC__||'';
    var lines=cleanLines(src);
    var stage=document.getElementById('m-stage');
    if(!stage)return;
    stage.innerHTML='';
    var fb=document.getElementById('m-fallback');
    if(fb)fb.style.display='none';
    if(!lines.length){showFallback(src,'');return;}
    var head=lines[0].trim();
    var svg=null;
    if(/^(flowchart|graph)\b/i.test(head)){
      var dm=head.match(/\b(TD|TB|LR|RL)\b/i);
      svg=renderFlow(lines,dm?dm[1].toUpperCase():'TD');
    }else if(/^sequenceDiagram\b/i.test(head)){
      svg=renderSequence(lines);
    }else if(/^pie\b/i.test(head)){
      svg=renderPie(lines);
    }else if(/^mindmap\b/i.test(head)){
      svg=renderMindmap(lines);
    }
    if(svg){stage.appendChild(svg);}
    else{showFallback(src,'(Offline diagram preview)');}
  }
  render();
  window.addEventListener('lumo-theme-change',render);
})();
"""
}
