export const modes = ["VULNERABLE", "PROTECTED"];
export const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
export const finalStates = new Set(["COMPLETED", "FAILED", "CANCELLED", "INCONCLUSIVE"]);

const dateFormat = new Intl.DateTimeFormat("ru-RU", {dateStyle: "medium", timeStyle: "medium"});
const stateLabels = {
    PENDING: ["Ожидает запуска", "neutral"],
    PREPARING: ["Подготовка", "active"],
    RUNNING: ["Выполняется", "active"],
    FINALIZING: ["Завершение", "active"],
    COMPLETED: ["Завершено", "okay"],
    FAILED: ["Ошибка", "danger"],
    CANCELLED: ["Отменено", "neutral"],
    INCONCLUSIVE: ["Неполный результат", "warn"],
};

export function el(tag, attrs, ...children) {
    const element = document.createElement(tag);
    for (const [key, value] of Object.entries(attrs ?? {})) {
        element.setAttribute(key, value);
    }
    element.append(...children.filter(child => child != null));
    return element;
}

export function button(label, onClick, className = "button") {
    const element = el("button", {type: "button", class: className}, label);
    element.addEventListener("click", onClick);
    return element;
}

export function link(label, href, className = "link") {
    return el("a", {href, class: className, "data-route": ""}, label);
}

export const trialHref = id => "/trials/" + encodeURIComponent(id);
export const trialName = trial => trial.name || trial.trialId;

export function time(value) {
    const date = new Date(value);
    return el("time", {datetime: value}, Number.isNaN(date.getTime()) ? "—" : dateFormat.format(date));
}

export function badge(label, tone = "neutral") {
    return el("span", {class: "badge " + tone}, label);
}

export function stateBadge(state) {
    return badge(...(Object.hasOwn(stateLabels, state) ? stateLabels[state] : [state || "Нет данных"]));
}

export function placeholder(text, status = false) {
    return el("p", status ? {class: "state", role: "status"} : {class: "state"}, text);
}

export function problem(error, retry) {
    const details = el("div", {role: "alert"}, el("p", null, error.message));
    if (error.requestId) {
        details.append(el("p", {class: "muted"}, "Идентификатор запроса ", el("code", null, error.requestId)));
    }
    return el("div", {class: "problem"},
        details, retry ? button("Повторить", retry) : null);
}

export function table(label, columns, rows, className = "") {
    return el("div", {class: "table-scroll", tabindex: "0", role: "region", "aria-label": label},
        el("table", {class: className, "aria-label": label},
            el("thead", null, el("tr", null, ...columns.map(column => el("th", {scope: "col"}, column)))),
            el("tbody", null, ...rows)));
}

export function row(...cells) {
    return el("tr", null, ...cells.map(cell => el("td", null, cell)));
}

export function select(id, options) {
    const field = el("select", {id});
    for (const [value, label] of options) field.append(el("option", {value}, label));
    return field;
}

export function field(label, input, hint) {
    return el("div", {class: "field"}, el("label", {for: input.id}, label), input, hint);
}

export function pagination(label, onChange) {
    let offset = 0;
    let size = 20;
    let total = 0;
    const range = el("span", {class: "range", "aria-live": "polite"});
    const prev = button("Назад", () => onChange(offset - size));
    const next = button("Далее", () => onChange(offset + size));
    const element = el("nav", {class: "pagination", "aria-label": label},
        range, el("div", {class: "button-row"}, prev, next));

    return {
        element,
        update(newOffset, newSize, newTotal, busy = false) {
            offset = newOffset;
            size = newSize;
            total = newTotal;
            const end = Math.min(offset + size, total);
            const summary = total === 0 || offset >= total ? "0 из " + total : (offset + 1) + "–" + end + " из " + total;
            if (range.textContent !== summary) range.textContent = summary;
            prev.disabled = busy || offset < size;
            next.disabled = busy || offset + size >= total || offset + size > 100000;
            element.hidden = total === 0;
        },
    };
}
