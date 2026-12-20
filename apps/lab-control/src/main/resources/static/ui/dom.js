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

let hintSequence = 0;

export function hint(title, ...paragraphs) {
    const id = "hint-" + (++hintSequence);
    const tip = el("span", {id, role: "tooltip", class: "hint-tip"},
        el("strong", null, title), ...paragraphs.map(text => el("span", null, text)));
    const mark = el("button", {type: "button", class: "hint-mark", "aria-label": "Подробнее: " + title,
        "aria-describedby": id, "aria-expanded": "false"}, "?");
    const element = el("span", {class: "hint"}, mark, tip);

    function clipBox() {
        for (let node = element.parentElement; node && node !== document.body; node = node.parentElement) {
            const style = getComputedStyle(node);
            if (style.overflowX !== "visible" || style.overflowY !== "visible") return node.getBoundingClientRect();
        }
        return null;
    }

    function place() {
        tip.classList.remove("hint-left", "hint-fixed", "hint-up", "hint-float");
        tip.style.top = "";
        tip.style.left = "";
        const viewport = document.documentElement.clientWidth;
        if (viewport <= 680) {
            tip.classList.add("hint-fixed");
            tip.style.top = (mark.getBoundingClientRect().bottom + 8) + "px";
            return;
        }
        tip.style.display = "block";
        const box = tip.getBoundingClientRect();
        tip.style.display = "";
        if (box.right > viewport - 12) tip.classList.add("hint-left");
        const clip = clipBox();
        if (!clip || box.bottom <= clip.bottom) return;

        tip.classList.add("hint-up");
        tip.style.display = "block";
        const flipped = tip.getBoundingClientRect();
        tip.style.display = "";
        if (flipped.top >= clip.top) return;

        tip.classList.remove("hint-up", "hint-left");
        tip.classList.add("hint-float");
        const markBox = mark.getBoundingClientRect();
        tip.style.top = Math.max(8, Math.min(markBox.bottom + 8, window.innerHeight - box.height - 8)) + "px";
        tip.style.left = Math.max(16, Math.min(markBox.left, viewport - box.width - 16)) + "px";
    }

    let pinned = false;

    function outside(event) {
        if (!element.isConnected || !element.contains(event.target)) close();
    }

    function close() {
        pinned = false;
        element.classList.remove("hint-open");
        mark.setAttribute("aria-expanded", "false");
        document.removeEventListener("pointerdown", outside, true);
    }

    element.addEventListener("pointerenter", place);
    element.addEventListener("focusin", place);
    element.addEventListener("pointerleave", () => {
        if (!pinned) close();
    });
    element.addEventListener("focusout", () => {
        if (!pinned) close();
    });
    element.addEventListener("keydown", event => {
        if (event.key === "Escape") close();
    });
    mark.addEventListener("click", () => {
        if (pinned) {
            close();
            return;
        }
        pinned = true;
        element.classList.add("hint-open");
        mark.setAttribute("aria-expanded", "true");
        place();
        document.addEventListener("pointerdown", outside, true);
    });
    return element;
}

export function field(label, input, note, mark) {
    const caption = el("label", {for: input.id}, label);
    return el("div", {class: "field"},
        mark ? el("div", {class: "field-head"}, caption, mark) : caption, input, note);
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
