export function placeFloating(tip, anchor) {
    const box = tip.getBoundingClientRect();
    const width = document.documentElement.clientWidth;
    const height = document.documentElement.clientHeight;
    const gap = 8;
    const margin = 12;
    const below = anchor.bottom + gap;
    const above = anchor.top - gap - box.height;
    const under = below + box.height <= height - margin || above < margin;
    const left = Math.max(margin, Math.min(anchor.left, width - box.width - margin));
    tip.style.top = Math.max(margin, Math.min(under ? below : above, height - box.height - margin)) + "px";
    tip.style.left = left + "px";
    tip.style.transformOrigin = Math.max(0, anchor.left - left + anchor.width / 2) + "px " + (under ? "0" : "100%");
}
