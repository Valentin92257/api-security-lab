import {el, link, plural} from "./dom.js";
import {glossaryList} from "./glossary.js";
import {familyIcons, icon} from "./icons.js";
import {exampleRuns, lessons} from "./learning-data.js";
import {lessonContent, lessonParts} from "./lesson-data.js";
import {codeHunt, lessonHref, missionList, quizCard, taskHeading, todoBar} from "./lesson-tasks.js";
import {pairCases} from "./report-data.js";
import {reviewBoard} from "./review.js";
import {simulator} from "./simulator.js";
import {completeLessonPart, lessonProgress} from "./store.js";
import {venn} from "./venn.js";

const byFamily = new Map(lessons.map(lesson => [lesson.family, lesson]));

export function courseState() {
    return lessons.map(lesson => {
        const parts = lessonParts(lesson.family);
        const saved = lessonProgress(lesson.family);
        return {lesson, total: parts.length, done: parts.filter(part => saved.has(part)).length};
    });
}

export function courseList() {
    return el("ol", {class: "course"}, ...courseState().map(({lesson, total, done}) => el("li", null,
        el("a", {class: "course-item", href: lessonHref(lesson.family), "data-route": true},
            el("span", {class: "course-icon"}, icon(familyIcons[lesson.family])),
            el("span", {class: "course-text"}, el("strong", null, lesson.name), el("span", null, lesson.rule)),
            meter(done, total)))));
}

function meter(done, total) {
    return el("span", {class: "meter" + (done === total ? " full" : ""), role: "img", "aria-label": "Сделано " + done + " из " + total},
        ...Array.from({length: total}, (_, index) => el("i", {class: index < done ? "on" : null})));
}

export function showLearning(view, query) {
    const lesson = byFamily.get(query.get("lesson"));
    if (lesson) return showLesson(view, lesson);
    if (query.get("run") === "example") return showExample(view, query);
    return showCourse(view);
}

function showCourse({root}) {
    document.title = "Практикум | API Security Lab";
    const state = courseState();
    const finished = state.filter(item => item.done === item.total).length;
    root.append(
        el("header", {class: "page-head"}, el("h1", null, "Сломайте магазин и разберитесь, почему он сломался"),
            el("p", {class: "lead"}, "Пять атак на учебный магазин. Каждый ваш запрос уходит сразу в две его копии: без защиты и с защитой. Ничего запускать не нужно, всё работает прямо на странице.")),
        el("section", {"aria-labelledby": "course-title"},
            el("div", {class: "section-head"}, el("h2", {id: "course-title"}, "Пять атак"),
                el("span", {class: "muted"}, finished ? "Пройдено " + finished + " из " + state.length : "Начните с любой")),
            courseList()),
        el("section", {class: "split", "aria-labelledby": "example-title"},
            el("div", {class: "stack"}, el("h2", {id: "example-title"}, "Тренировочный разбор"),
                el("p", null, "Шесть кейсов из учебного прогона. Прочитайте факты, решите, что произошло, и сравните свой вывод с ответом. Так же устроен разбор настоящих прогонов."),
                el("p", null, link("Начать разбор", "/learn?run=example", "button primary"))),
            venn(pairCases(exampleRuns)).element),
        el("section", {"aria-labelledby": "glossary-title"}, el("h2", {id: "glossary-title"}, "Словарь"), glossaryList()));
}

function showLesson({root, notify}, lesson) {
    const {family} = lesson;
    const content = lessonContent[family];
    const parts = lessonParts(family);
    const index = lessons.indexOf(lesson);
    const next = lessons[(index + 1) % lessons.length];
    let done = lessonProgress(family);
    document.title = lesson.name + " | API Security Lab";

    const missions = missionList(content.missions, () => done);
    const status = el("p", {role: "status"});
    const tryTitle = el("h2", {id: "try-title", tabindex: "-1"}, "1. Попробуйте атаку");
    const codeTitle = taskHeading("code-title", "2. Найдите дыру в коде");
    const quizTitle = taskHeading("quiz-title", "3. Проверьте вывод");
    const todo = todoBar([
        {label: "Атака", parts: content.missions.map(([id]) => id), heading: tryTitle},
        {label: "Код", parts: ["code"], heading: codeTitle},
        {label: "Вывод", parts: ["quiz"], heading: quizTitle},
    ], () => done);
    const bench = simulator(family, content.task, complete);
    root.append(
        el("nav", {class: "lesson-nav", "aria-label": "Атаки"}, ...lessons.map(item => el("a", {
            href: lessonHref(item.family), "data-route": true, "aria-current": item === lesson ? "page" : null,
        }, icon(familyIcons[item.family]), el("span", null, item.name)))),
        el("header", {class: "page-head"}, el("h1", null, lesson.name), el("p", {class: "lead"}, lesson.rule)),
        el("section", {"aria-labelledby": "try-title"}, tryTitle, missions.element, bench),
        el("div", {class: "lesson-pair"},
            el("section", {"aria-labelledby": "code-title"}, codeTitle,
                codeHunt(content.code, done.has("code"), () => complete("code"))),
            el("section", {"aria-labelledby": "quiz-title"}, quizTitle,
                quizCard(content.quiz, done.has("quiz"), () => complete("quiz")),
                lesson.reference ? el("p", {class: "muted"}, "Подробнее: ", el("a", {class: "link", href: lesson.reference, target: "_blank",
                    rel: "noopener noreferrer"}, "материал OWASP")) : null)),
        el("footer", {class: "lesson-foot"}, link("Дальше: " + next.name, lessonHref(next.family), "button primary"), status), todo.element);
    update();

    function complete(part) {
        if (done.has(part)) return;
        done = completeLessonPart(family, part);
        update();
        if (parts.every(item => done.has(item))) notify("Атака \"" + lesson.name + "\" разобрана полностью");
    }

    function update() {
        missions.update();
        todo.update();
        const left = parts.filter(part => !done.has(part)).length;
        status.classList.toggle("sr-only", left > 0);
        status.textContent = left ? "Осталось " + plural(left, "задание", "задания", "заданий") : "Все задания выполнены";
    }
}

function showExample({root, signal, notify}, query) {
    document.title = "Тренировочный разбор | API Security Lab";
    const steps = new Map(lessons.flatMap(lesson => [...lesson.steps, ...(lesson.benign?.steps ?? [])]).flat()
        .map(step => [step.requestId, step]));
    const board = reviewBoard({
        pairs: pairCases(exampleRuns), scope: "example", signal, notify, practice: true, query,
        loadSteps: async (mode, ids) => ids.map(id => steps.get(id)),
    });
    root.append(el("p", {class: "crumbs"}, link("Практикум", "/learn")),
        el("header", {class: "page-head"}, el("h1", null, "Тренировочный разбор"),
            el("p", {class: "lead"}, "Данные учебные: таких запросов на стенде не было. Прочитайте, что известно о каждом магазине, и сделайте вывод сами. Потом сравните с ответом.")),
        board.element);
}
