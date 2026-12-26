import {el, field, modeClass, modeNames, modes, placeholder, problem, segmented} from "./dom.js";
import {missingOrder, readOrder} from "./sim-data.js";

const calm = matchMedia("(prefers-reduced-motion: reduce)");
const svg = "http://www.w3.org/2000/svg";
const requests = [[1, "№ 1, ваш"], [2, "№ 2, чужой"], [missingOrder, "№ " + missingOrder + ", такого нет"]];
const firstRequest = 2;
const height = 212;
const rows = [54, 106, 158];
const ends = {VULNERABLE: 45, PROTECTED: 167};

export function showLogin({api, root, signal}, message, enter) {
    document.title = "Вход | API Security Lab";
    root.append(el("div", {class: "login frame"}, loginForm(api, signal, message, enter), example()));
}

function example() {
    const answers = modes.map(mode => [mode, el("div", {class: "login-answer " + modeClass[mode]})]);
    const trunk = line("login-trunk");
    const branches = Object.entries(ends).map(([mode, y]) => {
        const branch = line(modeClass[mode]);
        branch.setAttribute("d", "M46 " + height / 2 + "C74 " + height / 2 + " 70 " + y + " 100 " + y);
        return branch;
    });
    const wires = document.createElementNS(svg, "svg");
    wires.setAttribute("viewBox", "0 0 100 " + height);
    wires.setAttribute("preserveAspectRatio", "none");
    wires.setAttribute("aria-hidden", "true");
    wires.append(trunk, ...branches);
    const picker = segmented("Номер заказа", requests, firstRequest, id => ask(id, true));

    function ask(id, moving) {
        const start = rows[requests.findIndex(([key]) => key === id)];
        trunk.setAttribute("d", "M0 " + start + "C26 " + start + " 22 " + height / 2 + " 46 " + height / 2);
        const reply = readOrder(id);
        for (const [mode, box] of answers) {
            const {status, effect, passage} = reply[mode];
            box.replaceChildren(el("p", {class: "login-status"}, String(status)), el("p", {class: "login-shop"}, modeNames[mode]),
                el("p", {class: "login-result"}, el("span", {class: effect ? "is-leaked" : null}, passage.result.text)));
        }
        if (!moving || calm.matches) return;
        wires.animate([{clipPath: "inset(0 100% 0 0)"}, {clipPath: "inset(0)"}], {duration: 260, easing: "cubic-bezier(.23, 1, .32, 1)"});
        for (const [, box] of answers) box.animate([{opacity: 0}, {opacity: 0, offset: .4}, {opacity: 1}], {duration: 320, easing: "ease-out"});
    }

    ask(firstRequest, false);
    return el("section", {class: "login-example", "aria-label": "Пример: один запрос в два магазина"},
        el("p", {class: "muted"}, "Вы Dave Mustaine. Какой заказ открыть?"),
        picker.element, wires, el("div", {class: "login-answers", "aria-live": "polite"}, ...answers.map(([, box]) => box)));
}

function line(className) {
    const path = document.createElementNS(svg, "path");
    path.setAttribute("class", className);
    return path;
}

function loginForm(api, signal, message, enter) {
    const token = el("input", {
        id: "operator-token", type: "password", required: true, autocomplete: "off",
        spellcheck: "false", "aria-describedby": "token-hint",
    });
    const submit = el("button", {type: "submit", class: "button primary"}, "Войти");
    const response = el("div", {class: "login-response"}, message ? placeholder(message, true) : null);
    const form = el("form", {class: "login-form", method: "post"}, el("h1", null, "Вход на стенд"),
        field("Токен оператора", token,
            el("p", {id: "token-hint", class: "muted"}, "Возьмите ", el("code", null, "LAB_OPERATOR_TOKEN"), " из файла .env")),
        response, submit);

    form.addEventListener("submit", async event => {
        event.preventDefault();
        const candidate = token.value.trim();
        if (!candidate || /\s/.test(candidate)) {
            response.replaceChildren(problem(new Error("Введите токен без пробелов")));
            token.setAttribute("aria-invalid", "true");
            token.focus();
            return;
        }
        token.removeAttribute("aria-invalid");
        response.replaceChildren();
        submit.disabled = true;
        submit.textContent = "Проверяем токен...";
        try {
            await api.signIn(candidate, signal);
            await enter();
            token.value = "";
        } catch (error) {
            if (signal.aborted) return;
            submit.disabled = false;
            submit.textContent = "Войти";
            if (error.status === 401 || error.status === 403) {
                response.replaceChildren(problem({message: "Токен не подошёл. Проверьте значение в .env", requestId: error.requestId}));
                token.value = "";
                token.setAttribute("aria-invalid", "true");
                token.focus();
            } else {
                response.replaceChildren(problem(error));
            }
        }
    });
    return form;
}
