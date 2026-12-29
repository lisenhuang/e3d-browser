// The native capture loop calls this function in a private WKContentWorld.
// Keep page scripts, URLs and pixel data out of each other's execution worlds.
(() => {
    const nearby = new Set(), identities = new WeakMap(), blocked = new WeakMap();
    const prefix = Date.now().toString(36) + "-";
    const canvas = document.createElement("canvas");
    let serial = 0, lastScan = -Infinity, movingUntil = 0;
    const observer = new IntersectionObserver(entries => {
        for (const { target, isIntersecting } of entries) {
            if (isIntersecting) nearby.add(target);
            else nearby.delete(target);
        }
    });

    const moving = () => { movingUntil = performance.now() + 120; };
    addEventListener("scroll", moving, true);
    addEventListener("resize", moving);
    visualViewport?.addEventListener("resize", moving);
    visualViewport?.addEventListener("scroll", moving);

    function region(el, viewport) {
        const video = el.tagName === "VIDEO";
        if (video ? (el.paused || el.ended || el.readyState < 2 || !el.videoWidth ||
                     el.mediaKeys || el.srcObject || el.webkitDisplayingFullscreen)
                  : (!el.complete || !el.naturalWidth)) return;
        const source = el.currentSrc || el.src;
        if (!source || blocked.get(el) === source) return;
        const r = el.getBoundingClientRect();
        if (r.width < 64 || r.height < 48) return;
        const style = getComputedStyle(el);
        if (style.visibility !== "visible" || Number(style.opacity) < 0.95) return;

        let left = Math.max(viewport.offsetLeft, r.left);
        let top = Math.max(viewport.offsetTop, r.top);
        let right = Math.min(viewport.offsetLeft + viewport.width, r.right);
        let bottom = Math.min(viewport.offsetTop + viewport.height, r.bottom);
        let sx = r.left, sy = r.top, sw = r.width, sh = r.height;
        if (video) {
            if (style.transform !== "none" || [style.paddingTop, style.paddingRight, style.paddingBottom,
                style.paddingLeft, style.borderTopWidth, style.borderRightWidth, style.borderBottomWidth,
                style.borderLeftWidth].some(value => parseFloat(value) > 0)) return;
            // Match the displayed source crop and leave native controls uncovered.
            if (style.objectFit !== "fill") {
                const x = r.width / el.videoWidth, y = r.height / el.videoHeight;
                let scale = style.objectFit === "cover" ? Math.max(x, y) : Math.min(x, y);
                if (style.objectFit === "none") scale = 1;
                if (style.objectFit === "scale-down") scale = Math.min(1, scale);
                sw = el.videoWidth * scale;
                sh = el.videoHeight * scale;
                const [px, py] = style.objectPosition.split(" ");
                const shift = (value, space) => value.endsWith("%") ? parseFloat(value) * space / 100 : parseFloat(value);
                sx += shift(px, r.width - sw);
                sy += shift(py, r.height - sh);
            }
            left = Math.max(left, sx);
            top = Math.max(top, sy);
            right = Math.min(right, sx + sw);
            bottom = Math.min(bottom, sy + sh, r.bottom - (el.controls ? 54 : 0));
        }

        const w = right - left, h = bottom - top;
        if (!(w >= 64 && h >= 48)) return;
        // Leave obscured media flat rather than covering menus or captions.
        for (const x of [0.12, 0.5, 0.88]) for (const y of [0.12, 0.5, 0.88]) {
            if (document.elementFromPoint(left + x * w, top + y * h) !== el) return;
        }
        let record = identities.get(el);
        if (!record || record.source !== source) {
            record = { id: prefix + ++serial, source };
            identities.set(el, record);
        }
        const crop = [(left - sx) / sw, (top - sy) / sh, w / sw, h / sh];
        const id = record.id + "/" + Math.round(w) + "x" + Math.round(h) + "/" + crop.map(v => Math.round(v * 1000)).join(".");
        const rect = [(left - viewport.offsetLeft) / viewport.width, (top - viewport.offsetTop) / viewport.height,
                      w / viewport.width, h / viewport.height];
        return { el, video, source, id, rect, crop, w, h };
    }

    function videoFrame({ el, source, crop, w, h }) {
        const scale = Math.min(1.5, 960 / Math.max(w, h));
        const width = Math.round(w * scale), height = Math.round(h * scale);
        if (canvas.width !== width || canvas.height !== height) {
            canvas.width = width;
            canvas.height = height;
        }
        const [x, y, u, v] = crop;
        try {
            canvas.getContext("2d").drawImage(el,
                x * el.videoWidth, y * el.videoHeight, u * el.videoWidth, v * el.videoHeight,
                0, 0, width, height);
            return canvas.toDataURL("image/jpeg", 0.87).split(",")[1];
        } catch (error) {
            // Respect WebKit's cross-origin canvas restrictions. Reset any taint.
            if (error.name === "SecurityError") blocked.set(el, source);
            canvas.width = 0;
        }
    }

    globalThis.e3dCapture = () => {
        const now = performance.now();
        if (now < movingUntil || !visualViewport?.width || !visualViewport.height) return [];
        // Discover lazy-loaded media periodically, not on every video frame.
        if (now - lastScan > 900) {
            for (const el of document.querySelectorAll("img,video")) observer.observe(el);
            lastScan = now;
        }
        const candidates = [];
        for (const el of nearby) {
            if (!el.isConnected) { nearby.delete(el); continue; }
            const item = region(el, visualViewport);
            if (item) candidates.push(item);
        }
        candidates.sort((a, b) => b.w * b.h - a.w * a.h);
        const results = [];
        let hasVideo = false;
        for (const item of candidates) {
            const result = { id: item.id, rect: item.rect };
            if (item.video) {
                if (hasVideo) continue;
                result.jpeg = videoFrame(item);
                if (!result.jpeg) continue;
                hasVideo = true;
            }
            results.push(result);
            if (results.length === 4) break;
        }
        return results;
    };
})();
