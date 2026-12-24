import {button, clock, el, iconButton, link, loader, modeClass, modes, modeTag, placeholder, problem} from "./dom.js";
import {icon} from "./icons.js";
import {lessonNames} from "./learning-data.js";
import {lessonLink} from "./lesson-tasks.js";
import {casePassage, explainCase, issues, reviewQueue} from "./review-data.js";
import {explainStep, stepAction} from "./steps-data.js";
import {markReviewed, reviewedCases} from "./store.js";
import {trackBoard} from "./track.js";

const shownSteps = 20;
const signs = {leak: "breach", harm: "breach", noise: "bell", missed: "bellOff", unknown: "question", held: "check", spared: "check", quiet: "check", normal: "person"};
export function issueList(pairs, onPick) {
    const queue = reviewQueue(pairs);
    const found = [...issues].filter(([, issue]) => issue.attention)
        .map(([key, issue]) => [key, issue.label, queue.filter(item => item.issues.includes(key)).length]).filter(([, , count]) => count);
    if (!found.length) return null;
    return el("ul", {class: "issue-list"}, ...found.map(([key, label, count]) => el("li", null,
        el("button", {type: "button", onclick: () => onPick(key)}, el("span", {class: "queue-sign"}, icon(signs[key])),
            el("span", null, label), el("strong", {class: "numbers"}, count)))));
}

const guesses = [
    ["vulnerableOnly", "Сработала только без защиты"],
    ["both", "Сработала в обоих магазинах"],
    ["absent", "Не сработала нигде"],
    ["incomplete", "Данных не хватает"],
];

export function reviewBoard({pairs, scope, signal, notify, loadSteps, journalHref, practice = false, query}) {
    const queue = reviewQueue(pairs);
    let done = reviewedCases(scope);
    let filter = "all";
    let family = "";
    let search = "";
    let selected = null;
    let request;
    const answered = new Set();

    const list = el("ul", {class: "queue"});
    const progress = el("p", {class: "queue-progress", role: "status"});
    const inspector = el("section", {class: "inspector", tabindex: "-1", "aria-label": "Разбор кейса"});
    const filters = el("div", {class: "queue-filters", role: "group", "aria-label": "Какие кейсы показать"});
    const element = el("div", {class: "review"},
        el("div", {class: "review-side"}, progress, filters, ...extraFilters(), list), inspector);

    if (issues.has(query?.get("issue"))) filter = "issue:" + query.get("issue");
    const wanted = query?.get("case");
    selected = queue.find(item => item.caseId === wanted) ?? visible()[0] ?? queue[0] ?? null;
    render();
    let ready;
    if (selected) ready = inspect(false);
    else inspector.append(placeholder("Здесь появится разбор кейса."));
    list.addEventListener("keydown", walk);

    return {
        element, ready,
        showRegion: key => narrow("region:" + key),
        showIssue: key => narrow("issue:" + key),
        showCase(caseId) {
            const item = queue.find(entry => entry.caseId === caseId);
            if (!item) return;
            filter = "all";
            choose(item, true);
            element.scrollIntoView({block: "start"});
        },
    };

    function narrow(value) {
        filter = value;
        render();
        const first = visible()[0];
        if (first) choose(first, false);
        element.scrollIntoView({block: "start"});
    }

    function extraFilters() {
        const families = [...new Set(queue.map(item => item.family))];
        if (queue.length < 10 || families.length < 2) return [];
        const picker = el("select", {name: "case-family", "aria-label": "Атака", onchange: event => {
            family = event.target.value;
            render();
        }}, el("option", {value: ""}, "Все виды атак"), ...families.map(key => el("option", {value: key}, lessonNames.get(key) ?? key)));
        const input = el("input", {type: "search", name: "case-search", placeholder: "Название или код кейса", "aria-label": "Найти кейс", oninput: event => {
            search = event.target.value.trim().toLowerCase();
            render();
        }});
        return [el("div", {class: "queue-extra"}, picker, input)];
    }

    function visible() {
        return queue.filter(item => {
            if (family && item.family !== family) return false;
            if (search && !(item.title + " " + item.caseId).toLowerCase().includes(search)) return false;
            if (filter === "attention") return item.attention;
            if (filter === "calm") return !item.attention;
            if (filter.startsWith("region:")) return item.transition === filter.slice(7);
            if (filter.startsWith("issue:")) return item.issues.includes(filter.slice(6));
            return true;
        });
    }

    function render() {
        const attention = queue.filter(item => item.attention).length;
        const hidden = item => practice && !answered.has(item.caseId) && !done.has(item.caseId);
        const options = [["all", "Все", queue.length]];
        if (!practice) options.push(["attention", "Разобрать", attention], ["calm", "В порядке", queue.length - attention]);
        if (filter.startsWith("region:")) options.push([filter, "Из диаграммы", visible().length]);
        if (filter.startsWith("issue:")) options.push([filter, issues.get(filter.slice(6)).label, visible().length]);
        filters.replaceChildren(...options.map(([key, label, count]) => el("button", {
            type: "button", class: "chip", "aria-pressed": String(filter === key), onclick: () => {
                filter = key;
                render();
            },
        }, label, " ", el("span", {class: "numbers"}, count))));
        filters.hidden = options.length < 2;
        const goal = attention && !practice ? queue.filter(item => item.attention) : queue;
        progress.textContent = "Разобрано " + goal.filter(item => done.has(item.caseId)).length + " из " + goal.length;

        const items = visible();
        list.replaceChildren(...(items.length ? items.map(item => {
            const key = item.issues[0];
            const secret = hidden(item);
            return el("li", null, el("button", {
                type: "button", class: "queue-item" + (!secret && item.attention ? " attention" : ""), "data-case": item.caseId,
                "aria-current": item === selected ? "true" : null, onclick: () => choose(item, true),
            }, el("span", {class: "queue-sign"}, icon(secret ? "question" : signs[key])),
            el("span", {class: "queue-text"}, el("strong", null, titleOf(item)),
                el("span", null, secret ? "Решите сами" : key === "normal" ? lessonNames.get(item.family) ?? issues.get(key).label : issues.get(key).label)),
            done.has(item.caseId) ? el("span", {class: "queue-done", title: "Разобран"}, icon("check")) : null));
        }) : [el("li", null, placeholder("Таких кейсов нет."))]));
    }

    function titleOf(item) {
        return practice && item.attack ? lessonNames.get(item.family) ?? item.title : practice ? "Обычный покупатель" : item.title;
    }

    function episodeOf(item) {
        return modes.map(mode => item.pair.get(mode)?.episodeId).find(Boolean) ?? "не указан";
    }

    function walk(event) {
        if (event.key !== "ArrowDown" && event.key !== "ArrowUp") return;
        const items = [...list.querySelectorAll(".queue-item")];
        const next = items[items.indexOf(document.activeElement) + (event.key === "ArrowDown" ? 1 : -1)];
        if (!next) return;
        event.preventDefault();
        next.click();
        list.querySelector('[data-case="' + CSS.escape(next.dataset.case) + '"]')?.focus();
    }

    function choose(item, remember) {
        selected = item;
        const focused = list.contains(document.activeElement);
        render();
        if (focused) list.querySelector('[aria-current="true"]')?.focus({preventScroll: true});
        inspect(true);
        if (!remember) return;
        const params = new URLSearchParams(location.search);
        params.set("case", item.caseId);
        history.replaceState(history.state, "", location.pathname + "?" + params);
    }

    function inspect(animate) {
        request?.abort();
        request = new AbortController();
        const local = AbortSignal.any([signal, request.signal]);
        const item = selected;
        const secret = practice && item.attack && !answered.has(item.caseId) && !done.has(item.caseId);
        const board = trackBoard("Путь запроса: " + item.title);
        const evidence = el("div", {class: "evidence"}, loader("Загружаем запросы..."));
        const result = el("div", {class: "stack"});
        const replay = iconButton("play", "Проиграть", () => board.play(passages()), "quiet");
        let firstSteps = {};

        const passages = () => Object.fromEntries(modes.map(mode => [mode, casePassage(item.pair.get(mode), mode, firstSteps[mode])]));
        const masked = () => Object.fromEntries(Object.entries(passages()).map(([mode, passage]) => [mode, {
            ...passage, shop: {state: "unknown", text: "Решите сами"}, result: {state: "unknown", text: "Решите сами"},
        }]));

        inspector.style.minHeight = inspector.offsetHeight + "px";
        inspector.replaceChildren(...[
            el("header", {class: "inspector-head"},
                el("div", null, el("h3", null, titleOf(item)),
                    el("p", {class: "muted"}, ...(practice ? [item.caseId] : [lessonNames.get(item.family) ?? item.family, ", кейс ", el("code", null, item.caseId),
                        ", эпизод ", el("code", null, episodeOf(item))]))),
                secret ? null : replay),
            secret ? null : el("ul", {class: "issue-row"}, ...item.issues.map(key =>
                el("li", {class: issues.get(key).attention ? "attention" : null}, icon(signs[key]), issues.get(key).label))),
            board.element, result, evidence].filter(Boolean));

        board.show(secret ? masked() : passages());
        if (secret) result.replaceChildren(question());
        else result.replaceChildren(...answer());
        return readSteps();

        function question() {
            return el("div", {class: "guess"}, reasons(), el("p", {class: "quiz-question"}, "Что произошло с этой атакой?"),
                el("div", {class: "options"}, ...guesses.map(([key, label]) => button(label, () => {
                    answered.add(item.caseId);
                    render();
                    const right = key === item.transition;
                    replayInto(right);
                }, "option"))));
        }

        function reasons() {
            return el("div", {class: "reasons"}, ...modes.map(mode => el("div", {class: modeClass[mode]}, modeTag(mode),
                el("p", null, item.pair.get(mode)?.reason || "Результата нет: прогон не дошёл до этого кейса."))));
        }

        function replayInto(right) {
            const expected = guesses.find(([key]) => key === item.transition)?.[1] ?? issues.get(item.issues[0]).label;
            result.replaceChildren(el("p", {class: "feedback " + (right ? "yes" : "no"), role: "status"}, icon(right ? "check" : "cross"),
                el("span", null, right ? "Верно. " : "Не совсем. ", expected + ".")), ...answer());
            inspector.querySelector(".inspector-head").append(replay);
            void board.play(passages());
        }

        function answer() {
            const next = visible().find(entry => entry !== item && !done.has(entry.caseId));
            return [
                reasons(),
                el("ul", {class: "notes"}, ...explainCase(item).map(text => el("li", null, text))),
                el("div", {class: "button-row"},
                    done.has(item.caseId) ? null : button(next ? "Разобрано, дальше" : "Разобрано", () => finish(next), "button primary"),
                    lessonNames.has(item.family) ? lessonLink(item.family, lessonNames.get(item.family)) : null),
            ];
        }

        function finish(next) {
            done = markReviewed(scope, item.caseId);
            if (next) {
                choose(next, true);
                inspector.focus({preventScroll: true});
                inspector.scrollIntoView({block: "nearest"});
            } else {
                render();
                inspect(false);
                notify(queue.every(entry => done.has(entry.caseId)) ? "Все кейсы разобраны" : "Кейс разобран");
            }
        }

        async function readSteps() {
            try {
                const groups = await Promise.all(modes.map(async mode => {
                    const ids = item.pair.get(mode)?.requestIds ?? [];
                    return [mode, ids.length, ids.length ? await loadSteps(mode, ids.slice(0, shownSteps), local) : []];
                }));
                if (local.aborted) return;
                firstSteps = Object.fromEntries(groups.map(([mode, , steps]) => [mode, steps.at(-1)]));
                if (secret && !answered.has(item.caseId)) board.show(masked());
                else if (animate) void board.play(passages());
                else board.show(passages());
                evidence.replaceChildren(el("h4", null, "Запросы кейса"),
                    el("div", {class: "evidence-columns"}, ...groups.map(([mode, total, steps]) => stepColumn(mode, total, steps, item))));
            } catch (error) {
                if (!local.aborted) evidence.replaceChildren(problem(error, () => void readSteps()));
            } finally {
                if (!local.aborted) inspector.style.minHeight = "";
            }
        }
    }

    function stepColumn(mode, total, steps, item) {
        return el("div", {class: modeClass[mode]}, modeTag(mode),
            steps.length ? el("ol", {class: "step-list"}, ...steps.map(step => el("li", {title: explainStep(step)},
                el("span", {class: "numbers step-status"}, step.status ?? "нет"),
                el("span", null, el("strong", null, stepAction(step)), el("code", null, step.method + " " + step.route)),
                el("span", {class: "muted"}, clock(step.startedAt))))) : placeholder("Запросов нет."),
            journalHref && total ? link(total > shownSteps ? "Все " + total + " в журнале" : "Открыть в журнале",
                journalHref(mode, item.caseId)) : null);
    }
}
