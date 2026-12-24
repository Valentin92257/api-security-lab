import {el} from "./dom.js";
import {placeFloating} from "./floating.js";

let tip;

export function hideTip() {
    if (tip) tip.hidden = true;
}

export function withTip(element, content) {
    const show = () => {
        tip ??= document.body.appendChild(el("div", {class: "chart-tip", "aria-hidden": "true"}));
        tip.replaceChildren(...content());
        tip.hidden = false;
        placeFloating(tip, element.getBoundingClientRect());
    };
    element.addEventListener("pointerenter", show);
    element.addEventListener("focus", () => {
        if (element.matches(":focus-visible")) show();
    });
    element.addEventListener("pointerleave", hideTip);
    element.addEventListener("blur", hideTip);
    return element;
}

window.addEventListener("scroll", hideTip, true);
