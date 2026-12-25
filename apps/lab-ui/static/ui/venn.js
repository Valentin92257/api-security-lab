import {el, plural} from "./dom.js";
import {svg} from "./icons.js";
import {issues, packDots, reviewQueue} from "./review-data.js";
import {withTip} from "./tip.js";

const size = {width: 560, height: 352};
const open = {x: 212, y: 178, r: 126};
const shut = {x: 348, y: 178, r: 126};
const within = (circle, x, y, margin) => Math.hypot(x - circle.x, y - circle.y) <= circle.r - margin;
const beyond = (circle, x, y, margin) => Math.hypot(x - circle.x, y - circle.y) >= circle.r + margin;

const regions = [
    ["vulnerableOnly", "Только без защиты", 146, 118, {left: 86, top: 130, right: 226, bottom: 284},
        (x, y, m) => within(open, x, y, m) && beyond(shut, x, y, m)],
    ["both", "В обоих магазинах", 280, 118, {left: 222, top: 130, right: 338, bottom: 284},
        (x, y, m) => within(open, x, y, m) && within(shut, x, y, m)],
    ["protectedOnly", "Только с защитой", 414, 118, {left: 334, top: 130, right: 474, bottom: 284},
        (x, y, m) => beyond(open, x, y, m) && within(shut, x, y, m)],
    ["absent", "Нигде не сработали", 508, 300, {left: 452, top: 306, right: 560, bottom: 350},
        (x, y, m) => beyond(open, x, y, m) && beyond(shut, x, y, m)],
];

export function venn(pairs, {onRegion, onCase} = {}) {
    const queue = reviewQueue(pairs);
    const attacks = queue.filter(item => item.attack);
    const incomplete = attacks.filter(item => item.transition === "incomplete").length;
    const groups = regions.map(([key, label, x, y, box, inside]) => {
        const items = attacks.filter(item => item.transition === key);
        const {radius, points} = packDots(items.length, inside, box, key === "absent" ? 7 : 11);
        return svg("g", {class: "venn-region region-" + key},
            svg("text", {x, y, "text-anchor": "middle", class: "venn-count"}, String(items.length)),
            ...points.map(([cx, cy], index) => dot(items[index], cx, cy, radius)));
    });
    const picture = svg("svg", {viewBox: "0 0 " + size.width + " " + size.height, class: "venn", role: "img",
        "aria-label": regions.map(([key, label]) => label + ": " + attacks.filter(item => item.transition === key).length).join(", ")},
    svg("circle", {cx: open.x, cy: open.y, r: open.r, class: "venn-open"}),
    svg("circle", {cx: shut.x, cy: shut.y, r: shut.r, class: "venn-shut"}),
    svg("path", {d: "M280 71.9A126 126 0 0 1 280 284.1A126 126 0 0 1 280 71.9Z", class: "venn-both"}),
    svg("text", {x: 150, y: 34, "text-anchor": "middle", class: "venn-label"}, "Без защиты"),
    svg("text", {x: 410, y: 34, "text-anchor": "middle", class: "venn-label"}, "С защитой"),
    ...groups);
    const keys = regions.map(([key, label]) => {
        const count = attacks.filter(item => item.transition === key).length;
        const content = [el("i", {class: "region-key region-" + key}), el("span", null, label), el("strong", {class: "numbers"}, count)];
        return el("li", null, onRegion && count
            ? el("button", {type: "button", onclick: () => onRegion(key)}, ...content) : el("span", null, ...content));
    });

    return {
        attacks: attacks.length,
        element: el("figure", {class: "venn-box"}, picture,
            el("figcaption", null, el("p", {class: "venn-title"}, "Где атака сработала. Одна точка - один кейс"),
                el("ul", {class: "venn-keys"}, ...keys),
                incomplete ? el("p", {class: "muted"}, plural(incomplete, "кейс", "кейса", "кейсов")
                    + " без вывода, на диаграмме нет") : null)),
    };

    function dot(item, cx, cy, radius) {
        const mark = svg("circle", {cx, cy, r: radius, class: "venn-dot" + (onCase ? " active" : "")});
        withTip(mark, () => [el("strong", null, item.title), el("span", null, issues.get(item.issues[0]).label)]);
        if (onCase) mark.addEventListener("click", () => onCase(item.caseId));
        return mark;
    }
}
