import {createControlClient} from "./control.js";
import {el, field, link, placeholder, problem, uuid} from "./dom.js";
import {showHistory} from "./history.js";
import {showLearning} from "./learn.js";
import {showReport} from "./report.js";
import {showStart} from "./start.js";
import {showTrial} from "./trial.js";

const main = document.querySelector("main");
const navigation = document.querySelector(".main-nav");
const notice = document.querySelector("#notice");
let screen;
let noticeTimer;

const api = createControlClient(() => render("Сессия завершилась. Войдите снова.", true));

function notify(message) {
    clearTimeout(noticeTimer);
    notice.hidden = false;
    notice.textContent = message;
    noticeTimer = setTimeout(() => { notice.hidden = true; }, 3200);
}

function render(loginMessage = "", focus = false) {
    screen?.abort();
    screen = new AbortController();
    const signedIn = api.hasSession();
    navigation.hidden = !signedIn;
    const currentPath = location.pathname === "/index.html" ? "/" : location.pathname;
    for (const item of navigation.querySelectorAll(".nav-link")) {
        if (signedIn && item.pathname === currentPath) item.setAttribute("aria-current", "page");
        else item.removeAttribute("aria-current");
    }
    main.classList.toggle("login-page", !signedIn);
    document.title = "API Security Lab";
    main.replaceChildren();

    if (!signedIn) {
        showLogin(screen.signal, loginMessage);
        if (focus) main.querySelector("input").focus();
        return;
    }

    const view = {api, root: main, signal: screen.signal, notify, navigate};
    const [, id = "", section, incident] = location.pathname.match(
        /^\/trials\/([^/]+)(?:\/(report|incidents)(?:\/([^/]+))?)?$/,
    ) ?? [];
    const query = new URLSearchParams(location.search);
    if (location.pathname === "/" || location.pathname === "/index.html") {
        showHistory(view);
    } else if (currentPath === "/new") {
        showStart(view, query);
    } else if (currentPath === "/learn") {
        showLearning(view);
    } else if (uuid.test(id) && !section) {
        showTrial(view, id, query);
    } else if (uuid.test(id) && (!incident || (section === "incidents" && uuid.test(incident)))) {
        showReport(view, id, section, incident, query);
    } else {
        main.append(el("h1", null, "Страница не найдена"), link("Открыть историю", "/"));
    }
    if (focus) main.focus();
}

function navigate(href) {
    if (href === location.href) return;
    history.pushState(null, "", href);
    window.scrollTo(0, 0);
    render("", true);
}

function showLogin(signal, message) {
    document.title = "Доступ оператора | API Security Lab";
    const token = el("input", {
        id: "operator-token", type: "password", required: "", autocomplete: "off",
        spellcheck: "false", "aria-describedby": "token-hint",
    });
    const submit = el("button", {type: "submit", class: "button primary login-submit"}, "Войти");
    const response = el("div", {class: "login-feedback"});
    if (message) response.append(placeholder(message, true));

    const form = el("form", {class: "login-form", method: "post"}, el("h2", null, "Доступ оператора"),
        field("Токен оператора", token,
            el("p", {id: "token-hint", class: "muted"}, "Значение ", el("code", null, "LAB_OPERATOR_TOKEN"), " из файла .env.")),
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
        submit.textContent = "Проверяем токен…";
        try {
            await api.signIn(candidate, signal);
            token.value = "";
            render("", true);
        } catch (error) {
            if (signal.aborted) return;
            if (error.status === 401 || error.status === 403) {
                response.replaceChildren(problem({message: "Токен не принят", requestId: error.requestId}));
                token.value = "";
                token.setAttribute("aria-invalid", "true");
                token.focus();
            } else {
                response.replaceChildren(problem(error));
            }
        } finally {
            submit.disabled = false;
            submit.textContent = "Войти";
        }
    });

    main.append(el("section", {class: "login-layout", "aria-labelledby": "login-title"},
        el("div", {class: "login-intro"},
            el("img", {class: "login-art", src: "/ui/optical-bench.jpg", alt: "",
                width: 1440, height: 960, fetchpriority: "high"}),
            el("div", {class: "login-intro-copy"},
                el("h1", {id: "login-title"}, "Проверка защиты API"),
                el("p", null, "Сравнение двух режимов, журнал запросов и разбор инцидентов."))),
        el("div", {class: "login-side"}, form)));
}

document.querySelector("#signout").addEventListener("click", () => {
    api.signOut();
    notice.hidden = true;
    render("", true);
});

document.addEventListener("click", event => {
    if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    const anchor = event.target.closest?.("a[data-route]");
    if (!anchor || anchor.origin !== location.origin) return;
    event.preventDefault();
    navigate(anchor.href);
});

window.addEventListener("popstate", () => render("", true));
render();
