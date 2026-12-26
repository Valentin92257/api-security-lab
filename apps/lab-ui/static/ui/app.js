import {createControlClient} from "./control.js";
import {el, link, uuid} from "./dom.js";
import {showHistory} from "./history.js";
import {showLearning} from "./learn.js";
import {showLogin} from "./login.js";
import {showReport} from "./report.js";
import {showStart} from "./start.js";
import {showTrial} from "./trial.js";

const main = document.querySelector("main");
const navigation = document.querySelector(".main-nav");
const notice = document.querySelector("#notice");
const patience = 600;
let screen;
let noticeTimer;

const api = createControlClient(() => void render({message: "Сессия завершилась. Войдите снова.", focus: true}));

function notify(message) {
    clearTimeout(noticeTimer);
    notice.hidden = false;
    notice.textContent = message;
    noticeTimer = setTimeout(() => { notice.hidden = true; }, 3200);
}

function render({message = "", focus = false, top = false} = {}) {
    screen?.abort();
    const controller = new AbortController();
    screen = controller;
    const root = document.createDocumentFragment();
    const shown = Promise.withResolvers();
    const view = {api, root, signal: controller.signal, notify, navigate, shown: shown.promise};
    const signedIn = api.hasSession();
    document.title = "API Security Lab";
    const ready = signedIn ? openScreen(view) : showLogin(view, message, () => render({focus: true, top: true}));
    if (!ready) {
        reveal();
        return shown.promise;
    }
    main.setAttribute("aria-busy", "true");
    const timer = setTimeout(reveal, patience);
    controller.signal.addEventListener("abort", () => clearTimeout(timer), {once: true});
    ready.then(reveal, reveal);
    return shown.promise;

    function reveal() {
        if (controller.signal.aborted || !root.hasChildNodes()) return;
        markSection(signedIn);
        main.replaceChildren(root);
        main.removeAttribute("aria-busy");
        if (top) window.scrollTo(0, 0);
        if (focus) (signedIn ? main : main.querySelector("input")).focus({preventScroll: true});
        shown.resolve();
    }
}

function openScreen(view) {
    const {root} = view;
    const path = currentPath();
    const [, id = "", section, incident] = path.match(/^\/trials\/([^/]+)(?:\/(report|incidents)(?:\/([^/]+))?)?$/) ?? [];
    const query = new URLSearchParams(location.search);
    if (path === "/") return showHistory(view);
    if (path === "/new") return showStart(view, query);
    if (path === "/learn") return showLearning(view, query);
    if (uuid.test(id) && !section) return showTrial(view, id, query);
    if (uuid.test(id) && (!incident || (section === "incidents" && uuid.test(incident)))) {
        return showReport(view, id, section, incident, query);
    }
    root.append(el("h1", null, "Такой страницы нет"), link("Вернуться к прогонам", "/"));
}

function currentPath() {
    return location.pathname === "/index.html" ? "/" : location.pathname;
}

function markSection(signedIn) {
    const path = currentPath();
    navigation.hidden = !signedIn;
    for (const item of navigation.querySelectorAll(".nav-link")) {
        const inside = item.pathname === path || (item.pathname === "/" && path.startsWith("/trials/"));
        if (signedIn && inside) item.setAttribute("aria-current", "page");
        else item.removeAttribute("aria-current");
    }
}

function navigate(href) {
    if (href === location.href) return;
    history.pushState(null, "", href);
    void render({focus: true, top: true});
}

document.querySelector("#signout").addEventListener("click", () => {
    api.signOut();
    notice.hidden = true;
    void render({focus: true, top: true});
});

document.addEventListener("click", event => {
    if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    const anchor = event.target.closest?.("a[data-route]");
    if (!anchor || anchor.origin !== location.origin) return;
    event.preventDefault();
    navigate(anchor.href);
});

window.addEventListener("popstate", () => void render({focus: true}));
void render();
