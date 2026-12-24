import {el, modeClass, modes, modeTag} from "./dom.js";
import {icon} from "./icons.js";
import {term} from "./glossary.js";

const pause = millis => new Promise(resolve => setTimeout(resolve, millis));
const calm = window.matchMedia("(prefers-reduced-motion: reduce)");
const travelTime = 340;

const signs = {
    request: () => "person",
    gateway: state => state === "stop" ? "gateStop" : state === "unknown" ? "question" : "gate",
    shop: state => state === "none" ? "lockOpen" : state === "unknown" ? "question" : "lockShut",
    result: state => ({breach: "breach", held: "check", normal: "check"})[state] ?? "question",
    detector: state => ({alarm: "bell", false: "bell", silent: "bellOff", quiet: "bellOff"})[state] ?? "question",
};

const stopNames = {
    request: () => "Запрос",
    gateway: () => term("gateway"),
    shop: () => "Магазин",
    result: () => "Итог",
    detector: () => term("detector"),
};

export function trackBoard(label = "Путь запроса через два магазина") {
    const lanes = new Map(modes.map(mode => [mode, lane(mode)]));
    const element = el("div", {class: "track", role: "group", "aria-label": label},
        ...[...lanes.values()].map(item => item.element));
    let turn = 0;

    function show(passages) {
        turn++;
        for (const [mode, item] of lanes) item.show(passages[mode]);
    }

    async function play(passages) {
        const id = ++turn;
        if (calm.matches || !element.isConnected) {
            for (const [mode, item] of lanes) item.show(passages[mode]);
            return true;
        }
        await Promise.all([...lanes].map(([mode, item]) => item.travel(passages[mode], () => turn === id)));
        return turn === id;
    }

    return {element, show, play};
}

function lane(mode) {
    const stops = new Map(Object.keys(signs).map(kind => [kind, stop(kind)]));
    const token = el("span", {class: "track-token", "aria-hidden": "true", hidden: true});
    const row = el("div", {class: "track-row"}, ...[...stops.values()].map(item => item.element), token);
    const element = el("div", {class: "track-lane " + modeClass[mode]}, modeTag(mode), row);
    let motion;

    function fill(kind, passage) {
        const value = kind === "request" ? {state: "ready", text: passage.request} : passage[kind];
        stops.get(kind).set(value);
    }

    function show(passage) {
        motion?.cancel();
        token.hidden = true;
        for (const kind of stops.keys()) fill(kind, passage);
    }

    function centre(kind) {
        const box = stops.get(kind).node.getBoundingClientRect();
        const base = row.getBoundingClientRect();
        return "translate(" + (box.left - base.left + box.width / 2) + "px, " + (box.top - base.top + box.height / 2) + "px)";
    }

    async function travel(passage, current) {
        motion?.cancel();
        for (const [kind, item] of stops) if (kind !== "request") item.clear();
        fill("request", passage);
        token.classList.remove("refused");
        token.hidden = false;
        const route = passage.gateway.state === "stop" ? ["request", "gateway", "result"] : ["request", "gateway", "shop", "result"];
        if (route.length === 3) stops.get("shop").set({state: "skipped", text: "Запрос не дошёл"});

        for (let index = 1; index < route.length; index++) {
            const kind = route[index];
            motion = token.animate([{transform: centre(route[index - 1])}, {transform: centre(kind)}],
                {duration: travelTime, easing: "cubic-bezier(0.77, 0, 0.175, 1)", fill: "both"});
            try {
                await motion.finished;
            } catch {
                return;
            }
            if (!current()) return;
            fill(kind, passage);
            if (passage[kind].state === "stop") token.classList.add("refused");
            await pause(kind === "shop" ? 200 : 80);
            if (!current()) return;
        }
        token.hidden = true;
        fill("detector", passage);
    }

    return {element, show, travel};
}

function stop(kind) {
    const node = el("span", {class: "stop-node"}, icon(signs[kind]("")));
    const text = el("span", {class: "stop-text"});
    const element = el("div", {class: "stop stop-" + kind, "data-state": "idle"}, node,
        el("div", {class: "stop-info"}, el("span", {class: "stop-name"}, stopNames[kind]()), text));

    return {
        element,
        node,
        clear() {
            element.dataset.state = "idle";
            node.replaceChildren(icon(signs[kind]("")));
            text.textContent = "";
        },
        set(value) {
            element.dataset.state = value.state;
            node.replaceChildren(icon(signs[kind](value.state)));
            text.replaceChildren(...(value.title ? [el("strong", null, value.title), " "] : []), value.text);
        },
    };
}
