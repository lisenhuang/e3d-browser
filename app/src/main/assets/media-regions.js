(() => {
  // This script only returns page geometry; all image sampling happens in the app.
  const key = Symbol.for("pane.media-regions.v1");
  const state = window[key] || (window[key] = { ids: new WeakMap(), next: 1 });
  const out = [], vw = innerWidth, vh = innerHeight;
  if (!vw || !vh) return out;
  const intersect = (a,b) => [Math.max(a[0],b[0]), Math.max(a[1],b[1]), Math.min(a[2],b[2]), Math.min(a[3],b[3])];
  function visit(doc, ox, oy, clip, checkFrame, level) {
    const win = doc.defaultView;
    for (const el of doc.querySelectorAll("img,video,iframe")) {
      if (out.length >= 32) return;
      const r = el.getBoundingClientRect();
      if (!r.width || !r.height) continue;
      const box = [ox+r.left,oy+r.top,ox+r.right,oy+r.bottom];
      const v = intersect(box,clip);
      if (v[2]-v[0] < 12 || v[3]-v[1] < 12) continue;
      const css = win.getComputedStyle(el);
      if (css.visibility !== "visible" || +css.opacity === 0) continue;
      const hit = (x,y) => checkFrame(x,y) && doc.elementFromPoint(x-ox,y-oy) === el;
      if (el.tagName === "IFRAME") {
        try {
          if (level < 3 && el.contentDocument && !el.clientLeft && !el.clientTop)
            visit(el.contentDocument,box[0],box[1],v,hit,level+1);
        } catch (_) { /* Cross-origin frames remain native page content. */ }
        continue;
      }
      const video = el.tagName === "VIDEO";
      if (video ? (el.mediaKeys || (!el.videoWidth && !el.poster)) : (!el.complete || !el.naturalWidth)) continue;
      const width=v[2]-v[0], height=v[3]-v[1];
      let mask=0;
      for (let y=0;y<4;y++) for (let x=0;x<4;x++) {
        if(hit(v[0]+(x+.5)*width/4,v[1]+(y+.5)*height/4)) mask |= 1<<(y*4+x);
      }
      if (!mask) continue;
      const source = (el.currentSrc || el.src || "") + (video ? el.poster : "");
      let id=state.ids.get(el);
      if (!id || id.source!==source) { id={id:state.next++,source}; state.ids.set(el,id); }
      const crop=[(v[0]-box[0])/r.width,(v[1]-box[1])/r.height,(v[2]-box[0])/r.width,(v[3]-box[1])/r.height]
        .map(n=>Math.round(n*64)).join(".");
      const shape=Math.round(12*Math.log2(width/height));
      const moving=video && !el.paused && !el.ended;
      const phase=video && !moving ? Math.round((el.currentTime || 0)*10) : 0;
      const identity=id.id+"/"+crop+"/"+shape+"/"+phase;
      out.push([identity,v[0]/vw,v[1]/vh,v[2]/vw,v[3]/vh,mask,moving,
                video && el.controls ? Math.min(.45,28/height) : 0,
                Math.min(.5,(parseFloat(css.borderTopLeftRadius)||0)/width),
                Math.min(.5,(parseFloat(css.borderTopLeftRadius)||0)/height)]);
    }
  }
  visit(document,0,0,[0,0,vw,vh],()=>true,0);
  return out;
})()
