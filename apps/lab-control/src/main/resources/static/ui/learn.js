import {el} from "./dom.js";
import {exampleRuns, lessons} from "./learning-data.js";
import {reportInsights} from "./report-insights.js";

export function showLearning({root}) {
    document.title = "Учебный разбор | API Security Lab";
    root.append(
        el("header", {class: "learning-heading"},
            el("h1", {class: "page-title"}, "Учебный разбор"),
            el("p", null, "Выберите семейства и сравните, что показали защита, Gateway и Detector. Раздел использует заранее подготовленные учебные данные.")),
        el("dl", {class: "learning-baselines"},
            el("div", null, el("dt", null, "Обычная проверка"),
                el("dd", null, "Подтверждает ожидаемый результат. Например, покупатель может открыть свой заказ.")),
            el("div", null, el("dt", null, "Проверка безопасности"),
                el("dd", null, "Проверяет границу правила. Например, покупателю недоступен чужой заказ. Обе проверки можно автоматизировать."))),
        reportInsights(exampleRuns, lessons.map(lesson => lesson.family)),
        el("section", {class: "section", "aria-labelledby": "lesson-title"},
            el("h2", {id: "lesson-title"}, "Как читать результаты"),
            el("div", {class: "lesson-list"}, ...lessons.map((lesson, index) =>
                el("details", {class: "lesson"},
                    el("summary", null, el("span", {class: "lesson-family"}, lesson.family), lesson.name),
                    el("div", {class: "lesson-body"},
                        el("p", null, lesson.rule),
                        el("p", {class: "muted"}, "В графике это пример " + (index + 1) + "."),
                        el("details", null, el("summary", null, lesson.question), el("p", null, lesson.answer)),
                        lesson.reference ? el("a", {class: "link", href: lesson.reference, target: "_blank",
                            rel: "noopener noreferrer"}, "Материал OWASP") : null))))));
}
