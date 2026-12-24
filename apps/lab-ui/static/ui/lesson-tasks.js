import {button, el, link} from "./dom.js";
import {icon} from "./icons.js";

const calm = matchMedia("(prefers-reduced-motion: reduce)");

export function missionList(missions, done) {
    const items = new Map(missions.map(([id, text]) => [id, el("li", null, icon("check"), el("span", null, text))]));
    const count = el("span", {class: "muted numbers"});
    const element = el("div", {class: "missions"}, el("h3", null, "Задания ", count),
        el("ul", null, ...items.values()));
    update();
    return {element, update};

    function update() {
        for (const [id, item] of items) item.classList.toggle("done", done().has(id));
        count.textContent = [...items.keys()].filter(id => done().has(id)).length + " из " + items.size;
    }
}

export function taskHeading(id, text) {
    return el("h2", {id, class: "task-head", tabindex: "-1"}, text, icon("check"));
}

export function todoBar(steps, done) {
    const items = steps.map(({label, parts, heading}) => {
        const count = el("span", {class: "numbers"});
        const jump = el("button", {type: "button", onclick: () => {
            heading.focus({preventScroll: true});
            heading.scrollIntoView({behavior: calm.matches ? "auto" : "smooth"});
        }}, icon("check"), el("span", null, label, count));
        return {parts, heading, count, jump};
    });
    const element = el("nav", {class: "todo", "aria-label": "Что осталось на странице"},
        el("span", {class: "muted"}, "Осталось"), ...items.map(item => item.jump));
    return {element, update};

    function update() {
        for (const {parts, heading, count, jump} of items) {
            const ready = parts.filter(part => done().has(part)).length;
            jump.hidden = ready === parts.length;
            heading.classList.toggle("done", jump.hidden);
            count.textContent = parts.length > 1 ? " " + ready + " из " + parts.length : "";
        }
        element.hidden = items.every(item => item.jump.hidden);
    }
}

export function codeHunt(code, solved, complete) {
    const feedback = el("p", {class: "feedback", role: "status"});
    const lines = code.lines.map((text, index) => {
        const row = el("button", {type: "button", class: "code-line"}, el("code", null, text));
        row.addEventListener("click", () => pick(index));
        return row;
    });
    const listing = el("div", {class: "code is-open", role: "group", "aria-label": "Код магазина без защиты"}, ...lines);
    const reveal = button("Показать ответ", () => pick(code.answer), "quiet");
    const element = el("div", {class: "stack"}, el("p", null, code.question + " Нажмите на неё."), listing, feedback, reveal);
    if (solved) finish(false);
    return element;

    function pick(index) {
        for (const row of lines) row.classList.remove("wrong");
        if (index === code.answer) {
            finish(true);
            return;
        }
        lines[index].classList.add("wrong");
        feedback.className = "feedback no";
        feedback.replaceChildren(icon("cross"), el("span", null, code.wrong));
    }

    function finish(fresh) {
        for (const row of lines) {
            row.disabled = true;
            row.classList.remove("wrong");
        }
        lines[code.answer].classList.add("found");
        const fix = el("div", {class: "code-fix is-shut"}, el("span", {class: "code-caption"},
            code.caption ?? (code.replace ? "С защитой вместо этой строки:" : "С защитой здесь добавлено:")),
        ...code.fix.map(text => el("code", null, text)));
        if (code.replace) lines[code.answer].after(fix);
        else lines[code.answer].before(fix);
        feedback.className = "feedback yes";
        feedback.replaceChildren(icon("check"), el("span", null, code.why));
        reveal.hidden = true;
        if (fresh) complete();
    }
}

export function quizCard(quiz, solved, complete) {
    const feedback = el("p", {class: "feedback", role: "status"});
    const options = quiz.options.map(([text, right, note]) => {
        const option = el("button", {type: "button", class: "option", "aria-pressed": "false"}, text);
        option.addEventListener("click", () => choose(option, right, note));
        return option;
    });
    const element = el("div", {class: "stack"}, el("p", {class: "quiz-question"}, quiz.question),
        el("div", {class: "options"}, ...options), feedback);
    if (solved) {
        const index = quiz.options.findIndex(([, right]) => right);
        mark(options[index], true, quiz.options[index][2]);
    }
    return element;

    function choose(option, right, note) {
        mark(option, right, note);
        if (right) complete();
    }

    function mark(option, right, note) {
        for (const other of options) {
            other.setAttribute("aria-pressed", String(other === option));
            other.classList.remove("yes", "no");
        }
        option.classList.add(right ? "yes" : "no");
        feedback.className = "feedback " + (right ? "yes" : "no");
        feedback.replaceChildren(icon(right ? "check" : "cross"), el("span", null, note));
    }
}

export function lessonHref(family) {
    return "/learn?" + new URLSearchParams({lesson: family});
}

export function lessonLink(family, name) {
    return link("Потренироваться: " + name, lessonHref(family));
}
