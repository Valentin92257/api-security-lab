import {icon} from "./icons.js";

export const modes = ["VULNERABLE", "PROTECTED"];
export const modeNames = {VULNERABLE: "Без защиты", PROTECTED: "С защитой"};
export const modeClass = {VULNERABLE: "is-open", PROTECTED: "is-shut"};
export const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
export const finalStates = new Set(["COMPLETED", "FAILED", "CANCELLED", "INCONCLUSIVE"]);

const dateFormat = new Intl.DateTimeFormat("ru-RU", {day: "numeric", month: "long", hour: "2-digit", minute: "2-digit"});
const fullFormat = new Intl.DateTimeFormat("ru-RU", {dateStyle: "long", timeStyle: "medium"});
const clockFormat = new Intl.DateTimeFormat("ru-RU", {timeStyle: "medium"});
const pluralRules = new Intl.PluralRules("ru-RU");
const stateLabels = {
    PENDING: ["Ждёт очереди", "clock"],
    PREPARING: ["Готовим данные", "spin"],
    RUNNING: ["Идёт", "spin"],
    FINALIZING: ["Собираем отчёт", "spin"],
    COMPLETED: ["Завершён", "check"],
    FAILED: ["Ошибка", "cross"],
    CANCELLED: ["Отменён", "stop"],
    INCONCLUSIVE: ["Данные неполные", "question"],
};

export function el(tag, attrs, ...children) {
    const element = document.createElement(tag);
    for (const [key, value] of Object.entries(attrs ?? {})) {
        if (value == null || value === false) continue;
        if (key === "style") element.style.cssText = value;
        else if (typeof value === "function") element.addEventListener(key.slice(2), value);
        else element.setAttribute(key, value === true ? "" : value);
    }
    element.append(...children.flat().filter(child => child != null && child !== false));
    return element;
}

export function plural(count, one, few, many) {
    const form = pluralRules.select(count);
    return count + " " + (form === "one" ? one : form === "few" ? few : many);
}

export function button(label, onClick, className = "button") {
    return el("button", {type: "button", class: className, onclick: onClick}, label);
}

export function iconButton(name, label, onClick, className = "button") {
    return el("button", {type: "button", class: className, onclick: onClick}, icon(name), el("span", null, label));
}

export function link(label, href, className = "link") {
    return el("a", {href, class: className, "data-route": true}, label);
}

export const trialHref = id => "/trials/" + encodeURIComponent(id);
export const trialName = trial => trial.name || "Прогон " + trial.trialId.slice(0, 8);

function formatted(value, format) {
    const date = new Date(value);
    const known = !Number.isNaN(date.getTime());
    return el("time", {datetime: value, title: known ? fullFormat.format(date) : null}, known ? format.format(date) : "нет данных");
}

export const time = value => formatted(value, dateFormat);
export const fullTime = value => formatted(value, fullFormat);
export const clock = value => formatted(value, clockFormat);

export function modeTag(mode) {
    return el("span", {class: "mode-tag " + (modeClass[mode] ?? ""), title: mode},
        el("span", {class: "swatch", "aria-hidden": "true"}), modeNames[mode] ?? mode);
}

export function stateTag(state) {
    const [label, sign] = Object.hasOwn(stateLabels, state) ? stateLabels[state] : [state || "Нет данных", "question"];
    return el("span", {class: "state-tag sign-" + sign}, icon(sign), label);
}

export function placeholder(text, status = false) {
    return el("p", {class: "empty-line", role: status ? "status" : null}, text);
}

export function loader(text) {
    return el("p", {class: "empty-line loader", role: "status"}, text);
}

export function problem(error, retry) {
    return el("div", {class: "problem", role: "alert"}, icon("cross"),
        el("div", null, el("p", null, error.message),
            error.requestId ? el("p", {class: "muted"}, "Идентификатор запроса ", el("code", null, error.requestId)) : null),
        retry ? button("Повторить", retry) : null);
}

export function select(id, options) {
    return el("select", {id}, ...options.map(([value, label]) => el("option", {value}, label)));
}

export function field(label, input, note, mark) {
    return el("div", {class: "field"},
        el("div", {class: "field-head"}, el("label", {for: input.id}, label), mark), input, note);
}

export function segmented(label, options, value, onChange) {
    const buttons = options.map(([key, text]) => {
        const item = el("button", {type: "button", "aria-pressed": String(key === value)}, text);
        item.addEventListener("click", () => set(key, true));
        return [key, item];
    });

    function set(next, notify = false) {
        for (const [key, item] of buttons) item.setAttribute("aria-pressed", String(key === next));
        if (notify) onChange(next);
    }

    return {element: el("div", {class: "segmented", role: "group", "aria-label": label}, ...buttons.map(([, item]) => item)), set};
}

export function pagination(label, onChange) {
    let offset = 0;
    let size = 20;
    const range = el("span", {class: "muted numbers", "aria-live": "polite"});
    const prev = button("Назад", () => onChange(offset - size));
    const next = button("Дальше", () => onChange(offset + size));
    const element = el("nav", {class: "pagination", "aria-label": label}, prev, range, next);

    return {
        element,
        update(newOffset, newSize, total, busy = false) {
            offset = newOffset;
            size = newSize;
            const end = Math.min(offset + size, total);
            const summary = offset >= total ? "0 из " + total : (offset + 1) + " - " + end + " из " + total;
            if (range.textContent !== summary) range.textContent = summary;
            prev.disabled = busy || offset < size;
            next.disabled = busy || offset + size >= total || offset + size > 100000;
            element.hidden = total <= size && offset === 0;
        },
    };
}
