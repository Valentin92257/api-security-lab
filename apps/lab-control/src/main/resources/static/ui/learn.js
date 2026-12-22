import {el, modes, placeholder, row, table} from "./dom.js";
import {detectorBadge, effectBadge, gatewayBadge} from "./case-badges.js";
import {exampleRuns, lessons} from "./learning-data.js";
import {reportInsights} from "./report-insights.js";
import {stepsTable} from "./steps-table.js";

export function showLearning({root}) {
    document.title = "Учебный разбор | API Security Lab";
    const list = el("div", {class: "lesson-list"});
    const cards = lessons.map((lesson, index) => [lesson.family, lessonCard(lesson, index)]);

    root.append(
        el("header", {class: "learning-heading"},
            el("h1", {class: "page-title"}, "Учебный разбор"),
            el("p", null, "Выберите семейства и сравните, что показали защита, Gateway и Detector. Раздел использует заранее подготовленные учебные данные.")),
        el("dl", {class: "learning-baselines"},
            el("div", null, el("dt", null, "Обычная проверка"),
                el("dd", null, "Подтверждает ожидаемый результат. Например, покупатель может открыть свой заказ.")),
            el("div", null, el("dt", null, "Проверка безопасности"),
                el("dd", null, "Проверяет границу правила. Например, покупателю недоступен чужой заказ. Обе проверки можно автоматизировать."))),
        reportInsights(exampleRuns, lessons.map(lesson => lesson.family), null, selected => {
            const visible = cards.filter(([family]) => selected.has(family)).map(([, card]) => card);
            list.replaceChildren(...(visible.length
                ? visible
                : [placeholder("Выберите хотя бы одно семейство, чтобы увидеть примеры.")]));
        }),
        el("section", {class: "section", "aria-labelledby": "lesson-title"},
            el("h2", {id: "lesson-title"}, "Примеры и журнал"),
            el("p", {class: "muted learning-note"}, "Записи ниже синтетические. Они показывают, как читать отчёт, и не относятся к истории стенда."),
            list));
}

function lessonCard(lesson, index) {
    return el("details", {class: "lesson"},
        el("summary", null, el("span", {class: "lesson-family"}, lesson.family), lesson.name),
        el("div", {class: "lesson-body"},
            el("p", null, lesson.rule),
            el("p", {class: "muted"}, "В графике это пример " + (index + 1) + "."),
            results(lesson.effects, lesson.gateway, lesson.detection, lesson.reasons),
            journal(lesson.steps),
            ...(lesson.missing?.filter(Boolean).map(text =>
                el("p", {class: "report-note"}, "Чего не хватает для вывода: " + text)) ?? []),
            el("details", null, el("summary", null, lesson.question), el("p", null, lesson.answer)),
            lesson.reference ? el("a", {class: "link", href: lesson.reference, target: "_blank",
                rel: "noopener noreferrer"}, "Материал OWASP") : null,
            lesson.benign ? benignBlock(lesson.benign) : null));
}

function benignBlock(benign) {
    return el("div", {class: "lesson-benign"},
        el("h3", null, "Обычный трафик: " + benign.name),
        el("p", null, benign.note),
        el("p", {class: "muted"}, "В графике это " + benign.caseId.toLowerCase() + "."),
        results(benign.effects, benign.gateway, benign.detection, benign.reasons),
        journal(benign.steps));
}

function results(effects, gateway, detection, reasons) {
    const rows = modes.map((mode, index) => row(
        el("strong", {class: "mode-label " + mode.toLowerCase()}, mode),
        effectBadge(effects[index]), gatewayBadge(gateway[index]), detectorBadge(detection[index]),
        el("span", null, reasons[index])));
    return table("Результаты примера", ["Режим", "Эффект", "Gateway", "Detector", "Основание вывода"], rows, "lesson-results");
}

function journal(steps) {
    const element = stepsTable(steps.flat());
    return element ? el("div", {class: "lesson-journal"}, el("h3", null, "Журнал примера"), element) : null;
}
